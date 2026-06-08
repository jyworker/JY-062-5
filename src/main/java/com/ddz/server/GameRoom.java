package com.ddz.server;

import cn.hutool.core.util.IdUtil;
import com.ddz.common.Card;
import com.ddz.common.Gift;
import com.ddz.common.Message;
import com.ddz.common.MessageType;
import com.ddz.common.Player;
import com.ddz.common.Spectator;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;

public class GameRoom {
    private static final int NUM_PLAYERS = 3;
    private static final int SNAPSHOT_HISTORY_SIZE = 30;
    private static final int MAX_SPECTATORS = 500;

    private final Map<String, ClientHandler> players = new ConcurrentHashMap<>();
    private final List<String> playerIds = new ArrayList<>();
    private final Map<String, SpectatorHandler> spectators = new ConcurrentHashMap<>();

    private GameState gameState = GameState.WAITING;
    private final Set<String> readyPlayers = new CopyOnWriteArraySet<>();
    private int baseBid = 0;
    private int scoreMultiplier = 1;
    private Map<String, Integer> playCounts = new ConcurrentHashMap<>();

    private List<Card> deck;
    private List<Card> landlordCards;
    private int currentPlayerIndex = -1;
    private String landlordId = null;
    private int biddingTurn = 0;
    private int passCount = 0;
    private String lastPlayerId = null;
    private List<Card> lastPlayedCards = new ArrayList<>();
    private CardLogic.Play lastPlayType = null;

    private int stateVersion = 0;
    private GameStateSnapshot lastSnapshot = null;
    private final LinkedList<GameStateSnapshot> snapshotHistory = new LinkedList<>();
    private final ExecutorService spectatorBroadcastPool = Executors.newFixedThreadPool(4);

    private enum GameState {
        WAITING, BIDDING, PLAYING, INTERMISSION
    }

    public synchronized void addPlayer(ClientHandler clientHandler) {
        if (players.size() >= NUM_PLAYERS && !playerIds.contains(clientHandler.getPlayer().getId())) {
            clientHandler.sendMessage(new Message(MessageType.PROMPT, "房间已满，无法加入。"));
            try { clientHandler.getSocket().close(); } catch (Exception e) {}
            return;
        }

        String playerId = IdUtil.simpleUUID().substring(0, 8);
        Player player = clientHandler.getPlayer();
        player.setId(playerId);
        players.put(playerId, clientHandler);
        if (!playerIds.contains(playerId)) {
            playerIds.add(playerId);
        }

        System.out.println("玩家 " + player.getName() + "(" + playerId + ") 加入房间. 当前人数: " + players.size());

        Map<String, String> playerNames = getPlayerNamesMap();
        Map<String, Object> payload = new HashMap<>();
        payload.put("playerId", playerId);
        payload.put("playerNames", playerNames);
        broadcastAll(new Message(MessageType.REGISTER_SUCCESS, payload));

        if (players.size() == NUM_PLAYERS) {
            this.gameState = GameState.INTERMISSION;
            broadcastAll(new Message(MessageType.PROMPT, "玩家已满，请输入 'ready' 开始第一局游戏！"));
        }
    }

    public synchronized void addSpectator(SpectatorHandler handler) {
        if (spectators.size() >= MAX_SPECTATORS) {
            handler.sendMessage(new Message(MessageType.PROMPT, "观战人数已满，请稍后再试"));
            try { handler.getSocket().close(); } catch (Exception e) {}
            return;
        }

        String specId = "s_" + IdUtil.simpleUUID().substring(0, 6);
        handler.getSpectator().setId(specId);
        spectators.put(specId, handler);

        System.out.println("观众 " + handler.getSpectator().getName() + "(" + specId + ") 加入观战. 当前观众: " + spectators.size());

        Map<String, Object> regPayload = new HashMap<>();
        regPayload.put("spectatorId", specId);
        regPayload.put("spectatorCount", spectators.size());
        handler.sendMessage(new Message(MessageType.SPECTATOR_REGISTER_SUCCESS, regPayload));

        if (lastSnapshot != null) {
            handler.getSpectator().setLastStateVersion(0);
            handler.sendMessage(lastSnapshot.toFullMessage());
        }

        Map<String, Object> joinPayload = new HashMap<>();
        joinPayload.put("spectatorId", specId);
        joinPayload.put("name", handler.getSpectator().getName());
        joinPayload.put("count", spectators.size());
        broadcastSpectators(new Message(MessageType.SPECTATOR_JOIN, joinPayload));
        broadcastPlayers(new Message(MessageType.SPECTATOR_JOIN, joinPayload));

        broadcastSpectatorList();
    }

    public synchronized void removeSpectator(String spectatorId) {
        SpectatorHandler handler = spectators.remove(spectatorId);
        if (handler != null) {
            System.out.println("观众 " + handler.getSpectator().getName() + "(" + spectatorId + ") 离开观战. 当前观众: " + spectators.size());

            Map<String, Object> leavePayload = new HashMap<>();
            leavePayload.put("spectatorId", spectatorId);
            leavePayload.put("name", handler.getSpectator().getName());
            leavePayload.put("count", spectators.size());
            broadcastSpectators(new Message(MessageType.SPECTATOR_LEAVE, leavePayload));
            broadcastPlayers(new Message(MessageType.SPECTATOR_LEAVE, leavePayload));

            broadcastSpectatorList();
        }
    }

    private void broadcastSpectatorList() {
        List<Map<String, String>> list = new ArrayList<>();
        for (SpectatorHandler h : spectators.values()) {
            Map<String, String> entry = new HashMap<>();
            entry.put("id", h.getSpectator().getId());
            entry.put("name", h.getSpectator().getName());
            list.add(entry);
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("spectators", list);
        payload.put("count", spectators.size());
        Message msg = new Message(MessageType.SPECTATOR_LIST, payload);
        broadcastSpectators(msg);
    }

    public void handleDanmaku(String senderId, String text) {
        SpectatorHandler sender = spectators.get(senderId);
        String senderName = sender != null ? sender.getSpectator().getName() : "未知观众";

        Map<String, Object> payload = new HashMap<>();
        payload.put("senderId", senderId);
        payload.put("senderName", senderName);
        payload.put("text", text);
        Message danmakuMsg = new Message(MessageType.DANMAKU_BROADCAST, payload);

        broadcastSpectators(danmakuMsg);
        broadcastPlayers(danmakuMsg);
    }

    public void handleGift(String senderId, Gift gift) {
        SpectatorHandler sender = spectators.get(senderId);
        String senderName = sender != null ? sender.getSpectator().getName() : "未知观众";

        Map<String, Object> payload = new HashMap<>();
        payload.put("senderId", senderId);
        payload.put("senderName", senderName);
        payload.put("giftName", gift.getName());
        payload.put("giftValue", gift.getValue());
        payload.put("giftIcon", gift.getIcon());
        Message giftMsg = new Message(MessageType.GIFT_BROADCAST, payload);

        broadcastSpectators(giftMsg);
        broadcastPlayers(giftMsg);
    }

    public synchronized void handleReady(String playerId) {
        if (gameState != GameState.INTERMISSION) return;

        readyPlayers.add(playerId);
        broadcastAll(new Message(MessageType.PROMPT, "玩家 '" + getPlayerNamesMap().get(playerId) + "' 已准备。(" + readyPlayers.size() + "/" + NUM_PLAYERS + ")"));

        if (readyPlayers.size() == NUM_PLAYERS) {
            broadcastAll(new Message(MessageType.PROMPT, "所有玩家已准备，2秒后开始下一局..."));
            new Timer().schedule(new TimerTask() {
                @Override
                public void run() {
                    startGame();
                }
            }, 2000);
        }
    }

    private void resetForNewGame() {
        players.values().forEach(handler -> {
            handler.getPlayer().setLandlord(false);
            handler.getPlayer().getHand().clear();
        });
        this.readyPlayers.clear();
        this.baseBid = 1;
        this.scoreMultiplier = 1;
        this.playCounts.clear();
        this.landlordId = null;
        this.landlordCards = null;
        this.deck = null;
        this.lastPlayedCards = new ArrayList<>();
        this.lastPlayType = null;
        this.lastPlayerId = null;
        this.passCount = 0;
        this.biddingTurn = 0;
        this.currentPlayerIndex = -1;
    }

    private void startGame() {
        resetForNewGame();
        this.gameState = GameState.BIDDING;
        System.out.println("新一局游戏开始！");

        deck = new ArrayList<>();
        for (Card card : Card.values()) {
            if (card == Card.S || card == Card.B) deck.add(card);
            else for (int i = 0; i < 4; i++) deck.add(card);
        }
        Collections.shuffle(deck);

        landlordCards = new ArrayList<>(deck.subList(51, 54));

        Map<String, Object> gameStartPayload = new HashMap<>();
        gameStartPayload.put("playerNames", getPlayerNamesMap());
        broadcastAll(new Message(MessageType.GAME_START, gameStartPayload));

        for (int i = 0; i < NUM_PLAYERS; i++) {
            String playerId = playerIds.get(i);
            playCounts.put(playerId, 0);
            ClientHandler handler = players.get(playerId);
            List<Card> hand = new ArrayList<>(deck.subList(i * 17, (i + 1) * 17));
            hand.sort(Card.cardComparator());
            handler.setHand(hand);
            Map<String, Object> payload = new HashMap<>();
            payload.put("hand", hand);
            handler.sendMessage(new Message(MessageType.DEAL_CARDS, payload));
        }

        currentPlayerIndex = new Random().nextInt(NUM_PLAYERS);
        promptNextBidder();
        pushStateToSpectators();
    }

    private void promptNextBidder() {
        if (biddingTurn >= NUM_PLAYERS) {
            determineLandlord();
            return;
        }
        String bidderId = playerIds.get(currentPlayerIndex);
        Map<String, Object> payload = new HashMap<>();
        payload.put("bidderId", bidderId);
        payload.put("currentBid", baseBid);
        broadcastAll(new Message(MessageType.BID_INFO, payload));
        biddingTurn++;
    }

    public synchronized void handleBid(String playerId, int bid) {
        if (gameState != GameState.BIDDING || !playerId.equals(playerIds.get(currentPlayerIndex))) return;

        String playerName = getPlayerNamesMap().get(playerId);
        if (bid > baseBid && bid <= 3) {
            baseBid = bid;
            landlordId = playerId;
            broadcastAll(new Message(MessageType.PROMPT, "玩家 " + playerName + " 叫 " + bid + " 分!"));
            if (bid == 3) {
                determineLandlord();
                return;
            }
        } else {
            broadcastAll(new Message(MessageType.PROMPT, "玩家 " + playerName + " 不叫."));
        }

        currentPlayerIndex = (currentPlayerIndex + 1) % NUM_PLAYERS;
        promptNextBidder();
        pushStateToSpectators();
    }

    private void determineLandlord() {
        if (landlordId == null) {
            broadcastAll(new Message(MessageType.PROMPT, "无人叫地主，3秒后将重新发牌..."));
            try { Thread.sleep(3000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            startGame();
            return;
        }

        ClientHandler landlordHandler = players.get(landlordId);
        landlordHandler.getPlayer().setLandlord(true);
        landlordHandler.getHand().addAll(landlordCards);
        landlordHandler.getHand().sort(Card.cardComparator());
        currentPlayerIndex = playerIds.indexOf(landlordId);

        Map<String, Object> payload = new HashMap<>();
        payload.put("landlordId", landlordId);
        payload.put("landlordCards", landlordCards);
        broadcastAll(new Message(MessageType.LANDLORD_CONFIRMED, payload));

        Map<String, Object> handUpdatePayload = new HashMap<>();
        handUpdatePayload.put("hand", landlordHandler.getHand());
        landlordHandler.sendMessage(new Message(MessageType.DEAL_CARDS, handUpdatePayload));

        gameState = GameState.PLAYING;
        broadcastGameState();
        pushStateToSpectators();
    }

    public synchronized void handlePlay(String playerId, List<Card> cards) {
        if (gameState != GameState.PLAYING || !playerId.equals(playerIds.get(currentPlayerIndex))) {
            players.get(playerId).sendMessage(new Message(MessageType.PLAY_INVALID, "还没轮到你出牌！"));
            return;
        }
        if (cards == null || cards.isEmpty()) {
            players.get(playerId).sendMessage(new Message(MessageType.PLAY_INVALID, "出牌不能为空！"));
            return;
        }

        ClientHandler playerHandler = players.get(playerId);
        if (!playerHasCards(playerHandler.getHand(), cards)) {
            players.get(playerId).sendMessage(new Message(MessageType.PLAY_INVALID, "你没有这些牌！"));
            return;
        }

        CardLogic.Play currentPlay = CardLogic.getPlayType(cards);
        boolean isNewTurn = (lastPlayerId == null || lastPlayerId.equals(playerId));
        CardLogic.Play lastEffectivePlay = isNewTurn ? null : lastPlayType;

        if (currentPlay.getType() == CardLogic.CardType.INVALID) {
            players.get(playerId).sendMessage(new Message(MessageType.PLAY_INVALID, "出牌牌型不合法！"));
            return;
        }

        if (lastEffectivePlay != null && lastPlayedCards.size() != cards.size() && !currentPlay.isBombOrRocket()) {
            players.get(playerId).sendMessage(new Message(MessageType.PLAY_INVALID, "出牌数量与上家不一致！"));
            return;
        }

        if (!CardLogic.canPlay(lastEffectivePlay, currentPlay)) {
            players.get(playerId).sendMessage(new Message(MessageType.PLAY_INVALID, "你的牌没有上家的牌大！"));
            return;
        }

        if (currentPlay.isBombOrRocket()) {
            scoreMultiplier *= 2;
            broadcastAll(new Message(MessageType.PROMPT, "💣 炸弹出现！当前倍率 x" + scoreMultiplier));
        }

        playCounts.merge(playerId, 1, Integer::sum);

        for (Card cardToRemove : cards) {
            playerHandler.getHand().remove(cardToRemove);
        }

        lastPlayedCards = cards;
        lastPlayType = currentPlay;
        lastPlayerId = playerId;
        passCount = 0;

        String playerName = playerHandler.getPlayer().getName();
        broadcastAll(new Message(MessageType.PROMPT, "玩家 " + playerName + " 出了: " + formatCardsForPrompt(cards)));

        Map<String, Object> handUpdatePayload = new HashMap<>();
        handUpdatePayload.put("hand", playerHandler.getHand());
        playerHandler.sendMessage(new Message(MessageType.DEAL_CARDS, handUpdatePayload));

        if (playerHandler.getHand().isEmpty()) {
            endGame(playerId);
            return;
        }

        nextTurn();
        broadcastGameState();
        pushStateToSpectators();
    }

    private boolean playerHasCards(List<Card> hand, List<Card> cardsToPlay) {
        if (cardsToPlay.isEmpty()) return true;
        Map<Card, Long> handCounts = hand.stream()
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
        Map<Card, Long> playCountsMap = cardsToPlay.stream()
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));

        for (Map.Entry<Card, Long> entry : playCountsMap.entrySet()) {
            Card card = entry.getKey();
            Long countNeeded = entry.getValue();
            if (!handCounts.containsKey(card) || handCounts.get(card) < countNeeded) {
                return false;
            }
        }
        return true;
    }

    private void endGame(String winnerId) {
        this.gameState = GameState.INTERMISSION;
        this.readyPlayers.clear();

        Player winner = players.get(winnerId).getPlayer();
        boolean isLandlordWinner = winner.isLandlord();

        boolean isSpring = false;
        if (isLandlordWinner) {
            boolean farmersPlayed = playerIds.stream()
                    .filter(pid -> !pid.equals(landlordId))
                    .anyMatch(pid -> playCounts.getOrDefault(pid, 0) > 0);
            if (!farmersPlayed) {
                isSpring = true;
                scoreMultiplier *= 2;
            }
        } else {
            if (playCounts.getOrDefault(landlordId, 0) <= 1 && !landlordId.equals(winnerId)) {
                isSpring = true;
                scoreMultiplier *= 2;
            }
        }

        int finalScore = baseBid * scoreMultiplier;

        for (String pid : playerIds) {
            Player p = players.get(pid).getPlayer();
            if (p.isLandlord()) {
                p.addScore(isLandlordWinner ? finalScore * 2 : -finalScore * 2);
            } else {
                p.addScore(isLandlordWinner ? -finalScore : finalScore);
            }
        }

        Map<String, Object> payload = new HashMap<>();
        payload.put("winnerId", winnerId);
        payload.put("isLandlordTeamWin", isLandlordWinner);
        payload.put("baseBid", baseBid);
        payload.put("multiplier", scoreMultiplier);
        payload.put("isSpring", isSpring);
        payload.put("finalScoreChange", finalScore);
        payload.put("allPlayerScores", getPlayerScoresMap());

        broadcastAll(new Message(MessageType.GAME_OVER, payload));
        System.out.println("游戏结束，胜利者: " + winner.getName());
        pushStateToSpectators();
    }

    public synchronized void handlePass(String playerId) {
        if (gameState != GameState.PLAYING || !playerId.equals(playerIds.get(currentPlayerIndex))) {
            players.get(playerId).sendMessage(new Message(MessageType.PLAY_INVALID, "还没轮到你！"));
            return;
        }
        if (lastPlayerId == null || lastPlayerId.equals(playerId)) {
            players.get(playerId).sendMessage(new Message(MessageType.PLAY_INVALID, "你是第一个出牌或刚接了牌，不能PASS。"));
            return;
        }

        passCount++;
        String playerName = getPlayerNamesMap().get(playerId);
        broadcastAll(new Message(MessageType.PROMPT, "玩家 " + playerName + " PASS."));

        if (passCount == NUM_PLAYERS - 1) {
            passCount = 0;
            currentPlayerIndex = playerIds.indexOf(lastPlayerId);
            String nextPlayerName = getPlayerNamesMap().get(playerIds.get(currentPlayerIndex));
            lastPlayerId = null;
            lastPlayedCards.clear();
            lastPlayType = null;
            broadcastAll(new Message(MessageType.PROMPT, "所有人都PASS，现在由玩家 " + nextPlayerName + " 重新出牌."));
        } else {
            nextTurn();
        }

        broadcastGameState();
        pushStateToSpectators();
    }

    private void nextTurn() {
        currentPlayerIndex = (currentPlayerIndex + 1) % NUM_PLAYERS;
    }

    private void broadcastGameState() {
        Map<String, Object> payload = new HashMap<>();
        payload.put("currentPlayerId", playerIds.get(currentPlayerIndex));
        payload.put("lastPlayerId", lastPlayerId);
        payload.put("lastPlayedCards", lastPlayedCards);

        Map<String, Integer> handsCount = new HashMap<>();
        for (String pid : playerIds) {
            handsCount.put(pid, players.get(pid).getHand().size());
        }
        payload.put("handsCount", handsCount);

        broadcastAll(new Message(MessageType.GAME_UPDATE, payload));
    }

    private GameStateSnapshot buildSnapshot() {
        Map<String, Integer> handsCount = new HashMap<>();
        for (String pid : playerIds) {
            handsCount.put(pid, players.get(pid).getHand().size());
        }

        return new GameStateSnapshot(
                ++stateVersion,
                gameState.name(),
                currentPlayerIndex >= 0 && currentPlayerIndex < playerIds.size() ? playerIds.get(currentPlayerIndex) : null,
                lastPlayerId,
                lastPlayedCards,
                handsCount,
                landlordId,
                landlordCards,
                getPlayerNamesMap(),
                baseBid,
                scoreMultiplier
        );
    }

    private void pushStateToSpectators() {
        final GameStateSnapshot snapshot = buildSnapshot();

        synchronized (snapshotHistory) {
            snapshotHistory.addLast(snapshot);
            while (snapshotHistory.size() > SNAPSHOT_HISTORY_SIZE) {
                snapshotHistory.pollFirst();
            }
        }
        lastSnapshot = snapshot;

        spectatorBroadcastPool.execute(() -> {
            for (SpectatorHandler handler : spectators.values()) {
                try {
                    int spectatorVersion = handler.getSpectator().getLastStateVersion();
                    GameStateSnapshot prevSnap = findSnapshot(spectatorVersion);

                    if (prevSnap == null || spectatorVersion == 0) {
                        handler.sendMessage(snapshot.toFullMessage());
                    } else {
                        Map<String, Object> diff = GameStateSnapshot.computeDiff(prevSnap, snapshot);
                        handler.sendMessage(GameStateSnapshot.toDiffMessage(diff));
                    }
                    handler.getSpectator().setLastStateVersion(snapshot.getVersion());
                } catch (Exception e) {
                    System.err.println("推送状态给观众异常: " + e.getMessage());
                }
            }
        });
    }

    private GameStateSnapshot findSnapshot(int version) {
        if (version <= 0) return null;
        synchronized (snapshotHistory) {
            for (GameStateSnapshot s : snapshotHistory) {
                if (s.getVersion() == version) return s;
            }
        }
        return null;
    }

    public void handleChat(String senderId, String text) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("senderId", senderId);
        payload.put("text", text);
        broadcastAll(new Message(MessageType.CHAT_MESSAGE, payload));
    }

    public void removePlayer(String playerId) {
        ClientHandler handler = players.remove(playerId);
        if (handler != null) {
            playerIds.remove(playerId);
            readyPlayers.remove(playerId);
            String playerName = handler.getPlayer().getName();
            System.out.println("玩家 " + playerName + "(" + playerId + ") 已断开连接.");

            if (gameState != GameState.WAITING && players.size() < NUM_PLAYERS) {
                gameState = GameState.INTERMISSION;
                broadcastAll(new Message(MessageType.PROMPT, "玩家 " + playerName + " 已离开游戏，本局游戏结束。等待新玩家加入..."));
                pushStateToSpectators();
            }
        }
    }

    private Map<String, Integer> getPlayerScoresMap() {
        return players.values().stream()
                .map(ClientHandler::getPlayer)
                .collect(Collectors.toMap(Player::getId, Player::getScore));
    }

    private Map<String, String> getPlayerNamesMap() {
        return players.values().stream()
                .map(ClientHandler::getPlayer)
                .collect(Collectors.toMap(Player::getId, Player::getName));
    }

    private void broadcastAll(Message message) {
        broadcastPlayers(message);
        broadcastSpectators(message);
    }

    private void broadcastPlayers(Message message) {
        for (ClientHandler handler : players.values()) {
            handler.sendMessage(message);
        }
    }

    private void broadcastSpectators(Message message) {
        for (SpectatorHandler handler : spectators.values()) {
            handler.sendMessage(message);
        }
    }

    private String formatCardsForPrompt(List<Card> cards) {
        if (cards == null || cards.isEmpty()) return "";
        return cards.stream().map(Card::getDisplay).map(String::valueOf).collect(Collectors.joining(" "));
    }

    public int getSpectatorCount() {
        return spectators.size();
    }
}
