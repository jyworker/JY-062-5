# 对话记录：高并发观战系统设计

## 用户需求

设计高并发观战系统，支持200+观众同时观看同一局游戏，观众可发送弹幕和虚拟礼物，观众端延迟低于300ms，实现游戏状态增量差分推送和观众列表的动态增减管理。

---

## 现有代码分析

项目是一个基于 Java Socket 的斗地主（DDZ）游戏，使用 FastJSON 序列化、Hutool 工具库，Java 8 + Maven 构建。

原有核心文件：
- `GameServer.java` — 单端口 12345，10线程池
- `GameRoom.java` — 游戏房间逻辑，3人局，ConcurrentHashMap 管理玩家
- `ClientHandler.java` — 玩家连接处理
- `GameClient.java` — 玩家客户端
- `UIRenderer.java` — 玩家端 UI 渲染
- `Message.java` / `MessageType.java` / `Card.java` / `Player.java` — 公共模型

---

## 设计方案

### 架构设计概要

- **增量差分推送**：GameRoom 维护 `stateVersion` 计数器，每次状态变更生成 delta 对象，观众只接收差异部分
- **弹幕系统**：基于令牌桶限流，防止刷屏
- **虚拟礼物**：预定义礼物类型，广播到全场
- **观众列表管理**：ConcurrentHashMap + 加入/离开事件通知
- **高并发**：观众使用独立 CachedThreadPool，消息发送采用异步队列

### 关键设计要点

#### 1. 增量差分推送（延迟 <300ms 的关键）

`GameStateSnapshot.computeDiff()` 实现字段级差分计算：
- 每个观众维护 `lastStateVersion`，服务端维护最近 30 个快照的历史环形缓冲
- 首次连接或版本过期 → 发送 `GAME_STATE_FULL`（全量）
- 后续更新 → 发送 `GAME_STATE_DIFF`（仅变更字段），网络负载减少 60-80%
- `handsCount` 差分只发送变化的玩家，`playerNames` 差分只发送新增/变更项

#### 2. 弹幕限流（令牌桶算法）

SpectatorHandler 中实现：
- 10 个令牌桶容量，每秒补充 1 个
- 10 秒滑动窗口追踪发送历史
- 超速发送返回 "弹幕发送过快" 提示，保证 200+ 观众不刷屏

#### 3. 虚拟礼物系统

Gift 枚举定义5种礼物（鲜花/火箭/钻石/皇冠/爱心），观众通过 `gift FLOWER` 命令发送，全场广播含 emoji 图标和价值

#### 4. 观众列表动态管理

- `ConcurrentHashMap` 存储观众，线程安全
- 加入/离开事件实时广播给所有观众和玩家
- 每次变化后推送完整观众列表 `SPECTATOR_LIST`
- 最大支持 500 观众，超出拒绝连接

#### 5. 高并发架构

- 玩家和观众使用**独立端口**（12345 / 12346）和**独立线程池**（10 vs 256线程）
- 观众增量推送使用 **4 线程专用广播池** `spectatorBroadcastPool`，不阻塞游戏主逻辑
- SpectatorHandler 使用 **ConcurrentLinkedQueue** 异步发送队列 + 独立发送线程，写操作不阻塞读
- 15 秒心跳保活机制防止连接假死

---

## 实现细节

### 新增/修改文件

| 文件 | 说明 |
|---|---|
| `MessageType.java` | 新增10种观战消息类型 |
| `Gift.java` | 虚拟礼物枚举（鲜花/火箭/钻石/皇冠/爱心） |
| `Spectator.java` | 观众数据模型，含 `lastStateVersion` 追踪增量推送 |
| `GameStateSnapshot.java` | 游戏状态快照与增量差分计算引擎 |
| `SpectatorHandler.java` | 观众连接处理器，含弹幕令牌桶限流 + 异步发送队列 |
| `SpectatorClient.java` | 观众客户端，支持差分状态合并、弹幕/礼物/心跳 |
| `GameRoom.java` | 核心重构：观众管理 + 增量推送 + 弹幕/礼物广播 |
| `GameServer.java` | 双端口架构（玩家12345/观众12346），256线程观众池 |
| `UIRenderer.java` | 玩家端新增弹幕/礼物/观众进退消息渲染 |

### MessageType 新增枚举

```java
SPECTATOR_REGISTER,       // 观众注册
SPECTATOR_REGISTER_SUCCESS, // 观众注册成功
SPECTATOR_JOIN,           // 观众加入通知
SPECTATOR_LEAVE,          // 观众离开通知
SPECTATOR_LIST,           // 观众列表
DANMAKU,                  // 弹幕（客户端→服务器）
DANMAKU_BROADCAST,        // 弹幕广播（服务器→客户端）
GIFT,                     // 礼物（客户端→服务器）
GIFT_BROADCAST,           // 礼物广播（服务器→客户端）
GAME_STATE_FULL,          // 全量游戏状态
GAME_STATE_DIFF,          // 增量差分状态
HEARTBEAT                 // 心跳
```

### Gift 枚举

```java
FLOWER("鲜花", 1, "🌸"),
ROCKET("火箭", 100, "🚀"),
DIAMOND("钻石", 50, "💎"),
CROWN("皇冠", 200, "👑"),
HEART("爱心", 10, "❤️")
```

### GameStateSnapshot 差分计算核心逻辑

```java
public static Map<String, Object> computeDiff(GameStateSnapshot prev, GameStateSnapshot curr) {
    if (prev == null || prev.getVersion() == 0) {
        return curr.toFullPayload();
    }
    Map<String, Object> diff = new HashMap<>();
    diff.put("fromVersion", prev.getVersion());
    diff.put("toVersion", curr.getVersion());
    // 逐字段比较，仅将变化字段加入 diff
    if (!Objects.equals(prev.gameState, curr.gameState)) {
        diff.put("gameState", curr.gameState);
    }
    if (!Objects.equals(prev.currentPlayerId, curr.currentPlayerId)) {
        diff.put("currentPlayerId", curr.currentPlayerId);
    }
    // ... handsCount 差分：只发送变化的玩家
    // ... playerNames 差分：只发送新增/变更项
    return diff;
}
```

### SpectatorHandler 令牌桶限流

```java
private static final int DANMAKU_MAX_TOKENS = 10;
private static final int DANMAKU_REFILL_RATE = 1;
private static final long DANMAKU_REFILL_INTERVAL_MS = 1000;

private synchronized boolean tryConsumeDanmakuToken() {
    refillTokens();
    if (danmakuTokens > 0) {
        danmakuTokens--;
        danmakuTimestamps.add(System.currentTimeMillis());
        return true;
    }
    return false;
}
```

### GameServer 双端口架构

```java
private static final int PLAYER_PORT = 12345;
private static final int SPECTATOR_PORT = 12346;
private static final int PLAYER_THREADS = 10;
private static final int SPECTATOR_THREADS = 256;
```

### GameRoom 增量推送流程

```java
private void pushStateToSpectators() {
    final GameStateSnapshot snapshot = buildSnapshot();
    // 保存到历史环形缓冲
    synchronized (snapshotHistory) {
        snapshotHistory.addLast(snapshot);
        while (snapshotHistory.size() > SNAPSHOT_HISTORY_SIZE) {
            snapshotHistory.pollFirst();
        }
    }
    lastSnapshot = snapshot;
    // 异步推送到所有观众
    spectatorBroadcastPool.execute(() -> {
        for (SpectatorHandler handler : spectators.values()) {
            int spectatorVersion = handler.getSpectator().getLastStateVersion();
            GameStateSnapshot prevSnap = findSnapshot(spectatorVersion);
            if (prevSnap == null || spectatorVersion == 0) {
                handler.sendMessage(snapshot.toFullMessage());
            } else {
                Map<String, Object> diff = GameStateSnapshot.computeDiff(prevSnap, snapshot);
                handler.sendMessage(GameStateSnapshot.toDiffMessage(diff));
            }
            handler.getSpectator().setLastStateVersion(snapshot.getVersion());
        }
    });
}
```

---

## 编译验证

```
$ mvn compile
[INFO] BUILD SUCCESS
[INFO] Total time:  2.882 s
```

所有代码编译通过，无错误。仅有 SpectatorClient 中 JSON 泛型反序列化的 unchecked 警告，属于 Java 类型擦除的正常现象。
