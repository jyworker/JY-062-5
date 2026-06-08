package com.ddz.server;

import com.ddz.common.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

public class SpectatorHandler implements Runnable {

    private static final int DANMAKU_MAX_TOKENS = 10;
    private static final int DANMAKU_REFILL_RATE = 1;
    private static final long DANMAKU_REFILL_INTERVAL_MS = 1000;

    private final Socket socket;
    private final GameRoom gameRoom;
    private PrintWriter out;
    private BufferedReader in;
    private final Spectator spectator;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final ConcurrentLinkedQueue<Message> sendQueue = new ConcurrentLinkedQueue<>();
    private final Thread sendThread;

    private final LinkedList<Long> danmakuTimestamps = new LinkedList<>();
    private int danmakuTokens = DANMAKU_MAX_TOKENS;
    private long lastRefillTime = System.currentTimeMillis();

    public SpectatorHandler(Socket socket, GameRoom gameRoom) {
        this.socket = socket;
        this.gameRoom = gameRoom;
        this.spectator = new Spectator();
        this.sendThread = new Thread(this::sendLoop);
    }

    @Override
    public void run() {
        try {
            out = new PrintWriter(socket.getOutputStream(), true);
            in = new BufferedReader(new InputStreamReader(socket.getInputStream()));

            sendThread.setDaemon(true);
            sendThread.start();

            String regLine = in.readLine();
            if (regLine == null) return;

            Message regMsg = Message.fromJson(regLine);
            if (regMsg.getType() == MessageType.SPECTATOR_REGISTER) {
                String name = regMsg.a(String.class);
                if (name == null || name.trim().isEmpty()) {
                    name = "观众" + System.currentTimeMillis() % 10000;
                }
                this.spectator.setName(name);
                gameRoom.addSpectator(this);
            } else {
                socket.close();
                return;
            }

            String line;
            while (running.get() && (line = in.readLine()) != null) {
                Message msg = Message.fromJson(line);
                handleMessage(msg);
            }
        } catch (IOException e) {
            // disconnected
        } finally {
            running.set(false);
            if (spectator.getId() != null) {
                gameRoom.removeSpectator(spectator.getId());
            }
            try {
                if (socket != null && !socket.isClosed()) socket.close();
            } catch (IOException e) { /* ignore */ }
        }
    }

    private void handleMessage(Message msg) {
        if (spectator.getId() == null) return;

        switch (msg.getType()) {
            case DANMAKU:
                String text = msg.a(String.class);
                if (text != null && !text.trim().isEmpty()) {
                    if (tryConsumeDanmakuToken()) {
                        gameRoom.handleDanmaku(spectator.getId(), text.trim());
                    } else {
                        sendMessage(new Message(MessageType.PROMPT, "弹幕发送过快，请稍后再试"));
                    }
                }
                break;
            case GIFT:
                String giftName = msg.a(String.class);
                if (giftName != null) {
                    Gift gift = Gift.fromName(giftName);
                    if (gift != null) {
                        gameRoom.handleGift(spectator.getId(), gift);
                    } else {
                        sendMessage(new Message(MessageType.PROMPT, "未知礼物类型: " + giftName));
                    }
                }
                break;
            case HEARTBEAT:
                sendMessage(new Message(MessageType.HEARTBEAT, null));
                break;
            default:
                break;
        }
    }

    private synchronized boolean tryConsumeDanmakuToken() {
        refillTokens();
        if (danmakuTokens > 0) {
            danmakuTokens--;
            danmakuTimestamps.add(System.currentTimeMillis());
            return true;
        }
        return false;
    }

    private void refillTokens() {
        long now = System.currentTimeMillis();
        long elapsed = now - lastRefillTime;
        int tokensToAdd = (int) (elapsed / DANMAKU_REFILL_INTERVAL_MS) * DANMAKU_REFILL_RATE;
        if (tokensToAdd > 0) {
            danmakuTokens = Math.min(DANMAKU_MAX_TOKENS, danmakuTokens + tokensToAdd);
            lastRefillTime = now;
        }
        long cutoff = now - 10000;
        while (!danmakuTimestamps.isEmpty() && danmakuTimestamps.peekFirst() < cutoff) {
            danmakuTimestamps.pollFirst();
        }
    }

    private void sendLoop() {
        try {
            while (running.get()) {
                Message msg = sendQueue.poll();
                if (msg != null) {
                    String json = msg.toString();
                    out.println(json);
                    out.flush();
                } else {
                    Thread.sleep(1);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public void sendMessage(Message message) {
        sendQueue.offer(message);
    }

    public Spectator getSpectator() {
        return spectator;
    }

    public Socket getSocket() {
        return socket;
    }
}
