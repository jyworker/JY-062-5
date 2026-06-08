package com.ddz.server;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class GameServer {
    private static final int PLAYER_PORT = 12345;
    private static final int SPECTATOR_PORT = 12346;
    private static final int PLAYER_THREADS = 10;
    private static final int SPECTATOR_THREADS = 256;

    public void start() {
        ExecutorService playerPool = Executors.newFixedThreadPool(PLAYER_THREADS);
        ExecutorService spectatorPool = Executors.newFixedThreadPool(SPECTATOR_THREADS);
        GameRoom gameRoom = new GameRoom();

        new Thread(() -> startPlayerServer(gameRoom, playerPool), "PlayerServer").start();
        new Thread(() -> startSpectatorServer(gameRoom, spectatorPool), "SpectatorServer").start();

        System.out.println("斗地主服务器已启动:");
        System.out.println("  玩家端口: " + PLAYER_PORT);
        System.out.println("  观众端口: " + SPECTATOR_PORT);
    }

    private void startPlayerServer(GameRoom gameRoom, ExecutorService pool) {
        try (ServerSocket serverSocket = new ServerSocket(PLAYER_PORT)) {
            System.out.println("等待玩家连接...");
            while (true) {
                Socket clientSocket = serverSocket.accept();
                System.out.println("新玩家连接: " + clientSocket.getRemoteSocketAddress());
                pool.execute(new ClientHandler(clientSocket, gameRoom));
            }
        } catch (IOException e) {
            System.err.println("玩家服务器启动失败: " + e.getMessage());
        } finally {
            pool.shutdown();
        }
    }

    private void startSpectatorServer(GameRoom gameRoom, ExecutorService pool) {
        try (ServerSocket serverSocket = new ServerSocket(SPECTATOR_PORT)) {
            System.out.println("等待观众连接...");
            while (true) {
                Socket clientSocket = serverSocket.accept();
                System.out.println("新观众连接: " + clientSocket.getRemoteSocketAddress());
                pool.execute(new SpectatorHandler(clientSocket, gameRoom));
            }
        } catch (IOException e) {
            System.err.println("观众服务器启动失败: " + e.getMessage());
        } finally {
            pool.shutdown();
        }
    }
}
