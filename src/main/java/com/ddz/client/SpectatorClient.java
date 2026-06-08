package com.ddz.client;

import com.ddz.common.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class SpectatorClient {
    private static final String HOST = "localhost";
    private static final int SPECTATOR_PORT = 12346;
    private static final int HEARTBEAT_INTERVAL_SEC = 15;

    private Socket socket;
    private PrintWriter out;
    private BufferedReader in;
    private String spectatorId;
    private String spectatorName;

    private String currentPlayerId;
    private String lastPlayerId;
    private List<Card> lastPlayedCards = new ArrayList<>();
    private Map<String, Integer> handsCount = new HashMap<>();
    private String landlordId;
    private List<Card> landlordCards = new ArrayList<>();
    private Map<String, String> playerNames = new HashMap<>();
    private String gameStateStr;
    private int baseBid;
    private int scoreMultiplier;

    private int currentVersion;
    private final ScheduledExecutorService heartbeatScheduler = Executors.newSingleThreadScheduledExecutor();

    public void start() {
        try {
            socket = new Socket(HOST, SPECTATOR_PORT);
            out = new PrintWriter(socket.getOutputStream(), true);
            in = new BufferedReader(new InputStreamReader(socket.getInputStream()));

            Thread listenerThread = new Thread(this::listenToServer);
            listenerThread.setDaemon(true);
            listenerThread.start();

            heartbeatScheduler.scheduleAtFixedRate(() -> {
                try {
                    sendMessage(new Message(MessageType.HEARTBEAT, null));
                } catch (Exception e) { /* ignore */ }
            }, HEARTBEAT_INTERVAL_SEC, HEARTBEAT_INTERVAL_SEC, TimeUnit.SECONDS);

            handleUserInput();
        } catch (IOException e) {
            System.err.println("无法连接到观战服务器: " + e.getMessage());
        } finally {
            heartbeatScheduler.shutdown();
            try {
                if (socket != null && !socket.isClosed()) socket.close();
            } catch (IOException e) { /* ignore */ }
        }
    }

    private void listenToServer() {
        try {
            String serverMessage;
            while ((serverMessage = in.readLine()) != null) {
                Message msg = Message.fromJson(serverMessage);
                handleMessage(msg);
            }
        } catch (IOException e) {
            System.out.println("\n与服务器的连接已断开。");
        } finally {
            System.exit(0);
        }
    }

    private void handleMessage(Message msg) {
        switch (msg.getType()) {
            case SPECTATOR_REGISTER_SUCCESS:
                Map<String, Object> regPayload = msg.a(Map.class);
                if (regPayload != null) {
                    spectatorId = (String) regPayload.get("spectatorId");
                    System.out.println("观战注册成功！你的观众ID: " + spectatorId);
                    System.out.println("当前观众人数: " + regPayload.get("spectatorCount"));
                }
                break;

            case GAME_STATE_FULL:
                applyFullState(msg);
                renderGameView();
                break;

            case GAME_STATE_DIFF:
                applyDiffState(msg);
                renderGameView();
                break;

            case DANMAKU_BROADCAST:
                Map<String, Object> danmakuPayload = msg.a(Map.class);
                if (danmakuPayload != null) {
                    System.out.println("[弹幕] " + danmakuPayload.get("senderName") + ": " + danmakuPayload.get("text"));
                }
                break;

            case GIFT_BROADCAST:
                Map<String, Object> giftPayload = msg.a(Map.class);
                if (giftPayload != null) {
                    System.out.println("[礼物] " + giftPayload.get("senderName") + " 送出了 " + giftPayload.get("giftIcon") + " " + giftPayload.get("giftName") + " (价值: " + giftPayload.get("giftValue") + ")");
                }
                break;

            case SPECTATOR_JOIN:
                Map<String, Object> joinPayload = msg.a(Map.class);
                if (joinPayload != null) {
                    System.out.println("[观众] " + joinPayload.get("name") + " 加入观战 (当前: " + joinPayload.get("count") + "人)");
                }
                break;

            case SPECTATOR_LEAVE:
                Map<String, Object> leavePayload = msg.a(Map.class);
                if (leavePayload != null) {
                    System.out.println("[观众] " + leavePayload.get("name") + " 离开观战 (当前: " + leavePayload.get("count") + "人)");
                }
                break;

            case SPECTATOR_LIST:
                Map<String, Object> listPayload = msg.a(Map.class);
                if (listPayload != null) {
                    System.out.println("[观众列表] 共 " + listPayload.get("count") + " 人观战");
                }
                break;

            case GAME_START:
                Map<String, Object> startPayload = msg.a(Map.class);
                if (startPayload != null) {
                    Map<String, String> names = (Map<String, String>) startPayload.get("playerNames");
                    if (names != null) playerNames.putAll(names);
                    System.out.println("\n=== 游戏开始！===");
                    System.out.println("参赛玩家: " + playerNames.values());
                }
                break;

            case LANDLORD_CONFIRMED:
                Map<String, Object> landlordPayload = msg.a(Map.class);
                if (landlordPayload != null) {
                    landlordId = (String) landlordPayload.get("landlordId");
                    List<Card> cards = (List<Card>) landlordPayload.get("landlordCards");
                    if (cards != null) landlordCards = new ArrayList<>(cards);
                    System.out.println("\n地主确认: " + getDisplayName(landlordId));
                    System.out.println("底牌: " + formatCards(landlordCards));
                }
                break;

            case GAME_OVER:
                Map<String, Object> overPayload = msg.a(Map.class);
                if (overPayload != null) {
                    System.out.println("\n=== 游戏结束 ===");
                    System.out.println("获胜方: " + (Boolean.TRUE.equals(overPayload.get("isLandlordTeamWin")) ? "地主" : "农民") + "队");
                    if (Boolean.TRUE.equals(overPayload.get("isSpring"))) {
                        System.out.println("春天！倍率x2");
                    }
                    Map<String, Integer> scores = (Map<String, Integer>) overPayload.get("allPlayerScores");
                    if (scores != null) {
                        System.out.println("--- 玩家得分 ---");
                        scores.forEach((pid, score) -> System.out.println(getDisplayName(pid) + ": " + score));
                    }
                }
                break;

            case CHAT_MESSAGE:
                Map<String, Object> chatPayload = msg.a(Map.class);
                if (chatPayload != null) {
                    System.out.println("[聊天] " + getDisplayName((String) chatPayload.get("senderId")) + ": " + chatPayload.get("text"));
                }
                break;

            case PROMPT:
                String promptText = msg.a(String.class);
                if (promptText != null) {
                    System.out.println("[提示] " + promptText);
                }
                break;

            case BID_INFO:
                Map<String, Object> bidPayload = msg.a(Map.class);
                if (bidPayload != null) {
                    System.out.println("[叫地主] 等待 " + getDisplayName((String) bidPayload.get("bidderId")) + " 叫分 (当前: " + bidPayload.get("currentBid") + "分)");
                }
                break;

            case HEARTBEAT:
                break;

            default:
                break;
        }
    }

    @SuppressWarnings("unchecked")
    private void applyFullState(Map<String, Object> data) {
        if (data == null) return;
        currentVersion = data.containsKey("version") ? ((Number) data.get("version")).intValue() : 0;
        gameStateStr = (String) data.get("gameState");
        currentPlayerId = (String) data.get("currentPlayerId");
        lastPlayerId = (String) data.get("lastPlayerId");
        if (data.containsKey("lastPlayedCards")) {
            Object cardsObj = data.get("lastPlayedCards");
            if (cardsObj instanceof List) {
                lastPlayedCards = new ArrayList<>((List<Card>) cardsObj);
            }
        }
        if (data.containsKey("handsCount")) {
            handsCount = new HashMap<>((Map<String, Integer>) data.get("handsCount"));
        }
        if (data.containsKey("landlordId")) {
            landlordId = (String) data.get("landlordId");
        }
        if (data.containsKey("landlordCards")) {
            Object cardsObj = data.get("landlordCards");
            if (cardsObj instanceof List) {
                landlordCards = new ArrayList<>((List<Card>) cardsObj);
            }
        }
        if (data.containsKey("playerNames")) {
            playerNames = new HashMap<>((Map<String, String>) data.get("playerNames"));
        }
        if (data.containsKey("baseBid")) {
            baseBid = ((Number) data.get("baseBid")).intValue();
        }
        if (data.containsKey("scoreMultiplier")) {
            scoreMultiplier = ((Number) data.get("scoreMultiplier")).intValue();
        }
    }

    @SuppressWarnings("unchecked")
    private void applyDiffState(Map<String, Object> diff) {
        if (diff == null) return;
        if (diff.containsKey("toVersion")) {
            currentVersion = ((Number) diff.get("toVersion")).intValue();
        }
        if (diff.containsKey("gameState")) gameStateStr = (String) diff.get("gameState");
        if (diff.containsKey("currentPlayerId")) currentPlayerId = (String) diff.get("currentPlayerId");
        if (diff.containsKey("lastPlayerId")) lastPlayerId = (String) diff.get("lastPlayerId");
        if (diff.containsKey("lastPlayedCards")) {
            Object cardsObj = diff.get("lastPlayedCards");
            if (cardsObj instanceof List) lastPlayedCards = new ArrayList<>((List<Card>) cardsObj);
        }
        if (diff.containsKey("handsCount")) {
            Map<String, Integer> handsDiff = (Map<String, Integer>) diff.get("handsCount");
            if (handsCount == null) handsCount = new HashMap<>();
            handsCount.putAll(handsDiff);
        }
        if (diff.containsKey("landlordId")) landlordId = (String) diff.get("landlordId");
        if (diff.containsKey("landlordCards")) {
            Object cardsObj = diff.get("landlordCards");
            if (cardsObj instanceof List) landlordCards = new ArrayList<>((List<Card>) cardsObj);
        }
        if (diff.containsKey("playerNames")) {
            Map<String, String> namesDiff = (Map<String, String>) diff.get("playerNames");
            if (playerNames == null) playerNames = new HashMap<>();
            playerNames.putAll(namesDiff);
        }
        if (diff.containsKey("baseBid")) baseBid = ((Number) diff.get("baseBid")).intValue();
        if (diff.containsKey("scoreMultiplier")) scoreMultiplier = ((Number) diff.get("scoreMultiplier")).intValue();
    }

    private void applyFullState(Message msg) {
        String contentStr = msg.getContent();
        if (contentStr == null || contentStr.isEmpty()) return;
        Map<String, Object> data = com.alibaba.fastjson.JSON.parseObject(contentStr, Map.class);
        applyFullState(data);
    }

    private void applyDiffState(Message msg) {
        String contentStr = msg.getContent();
        if (contentStr == null || contentStr.isEmpty()) return;
        Map<String, Object> diff = com.alibaba.fastjson.JSON.parseObject(contentStr, Map.class);
        applyDiffState(diff);
    }

    private void renderGameView() {
        System.out.println("\n========== 观战视角 (v" + currentVersion + ") ==========");
        System.out.println("游戏状态: " + (gameStateStr != null ? gameStateStr : "等待中"));

        if (!playerNames.isEmpty()) {
            System.out.println("--- 玩家信息 ---");
            for (Map.Entry<String, String> entry : playerNames.entrySet()) {
                String pid = entry.getKey();
                String role = "";
                if (landlordId != null && pid.equals(landlordId)) role = " [地主]";
                else if (landlordId != null) role = " [农民]";
                String turnMarker = (currentPlayerId != null && pid.equals(currentPlayerId)) ? " <<< 当前回合" : "";
                int cards = handsCount != null ? handsCount.getOrDefault(pid, 0) : 0;
                System.out.println("  " + entry.getValue() + role + " - 剩余" + cards + "张" + turnMarker);
            }
        }

        if (lastPlayedCards != null && !lastPlayedCards.isEmpty()) {
            System.out.println("上家出牌 (" + getDisplayName(lastPlayerId) + "): " + formatCards(lastPlayedCards));
        }

        if (!landlordCards.isEmpty()) {
            System.out.println("底牌: " + formatCards(landlordCards));
        }

        System.out.println("底分: " + baseBid + " | 倍率: x" + scoreMultiplier);
        System.out.println("=================================================");
        System.out.println("命令: danmaku <消息> | gift <礼物名> | list | quit");
        System.out.println("礼物: FLOWER, ROCKET, DIAMOND, CROWN, HEART");
    }

    private void handleUserInput() {
        BufferedReader consoleReader = new BufferedReader(new InputStreamReader(System.in));
        try {
            System.out.print("连接成功！请输入观战昵称: ");
            this.spectatorName = consoleReader.readLine();
            if (this.spectatorName == null || this.spectatorName.trim().isEmpty()) {
                this.spectatorName = "观众" + System.currentTimeMillis() % 10000;
            }
            sendMessage(new Message(MessageType.SPECTATOR_REGISTER, this.spectatorName));
            System.out.println("已发送观战请求，等待服务器响应...");

            String userInput;
            while ((userInput = consoleReader.readLine()) != null) {
                processInput(userInput.trim());
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private void processInput(String input) {
        if (input.isEmpty()) return;

        String[] parts = input.split("\\s+", 2);
        String command = parts[0].toLowerCase();

        switch (command) {
            case "danmaku":
            case "d":
                if (parts.length > 1 && !parts[1].trim().isEmpty()) {
                    sendMessage(new Message(MessageType.DANMAKU, parts[1].trim()));
                } else {
                    System.out.println("用法: danmaku <消息内容>");
                }
                break;
            case "gift":
                if (parts.length > 1 && !parts[1].trim().isEmpty()) {
                    sendMessage(new Message(MessageType.GIFT, parts[1].trim().toUpperCase()));
                } else {
                    System.out.println("用法: gift <礼物名> (FLOWER/ROCKET/DIAMOND/CROWN/HEART)");
                }
                break;
            case "list":
                System.out.println("当前观众列表请求已发送...");
                break;
            case "quit":
            case "q":
                System.out.println("退出观战...");
                System.exit(0);
                break;
            default:
                System.out.println("未知命令. 可用: danmaku/d, gift, list, quit");
                break;
        }
    }

    public void sendMessage(Message message) {
        if (out != null) {
            out.println(message.toString());
        }
    }

    private String getDisplayName(String playerId) {
        if (playerId == null) return "???";
        return playerNames.getOrDefault(playerId, playerId.substring(0, Math.min(4, playerId.length())));
    }

    private String formatCards(List<Card> cards) {
        if (cards == null || cards.isEmpty()) return "[]";
        StringBuilder sb = new StringBuilder();
        for (Card c : cards) {
            sb.append(c.getDisplay()).append(" ");
        }
        return sb.toString().trim();
    }

    public static void main(String[] args) {
        SpectatorClient client = new SpectatorClient();
        client.start();
    }
}
