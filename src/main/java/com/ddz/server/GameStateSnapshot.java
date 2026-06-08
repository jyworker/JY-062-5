package com.ddz.server;

import com.ddz.common.Card;
import com.ddz.common.Message;
import com.ddz.common.MessageType;

import java.util.*;

public class GameStateSnapshot {

    private final int version;
    private final String gameState;
    private final String currentPlayerId;
    private final String lastPlayerId;
    private final List<Card> lastPlayedCards;
    private final Map<String, Integer> handsCount;
    private final String landlordId;
    private final List<Card> landlordCards;
    private final Map<String, String> playerNames;
    private final int baseBid;
    private final int scoreMultiplier;

    public GameStateSnapshot(int version, String gameState, String currentPlayerId,
                             String lastPlayerId, List<Card> lastPlayedCards,
                             Map<String, Integer> handsCount, String landlordId,
                             List<Card> landlordCards, Map<String, String> playerNames,
                             int baseBid, int scoreMultiplier) {
        this.version = version;
        this.gameState = gameState;
        this.currentPlayerId = currentPlayerId;
        this.lastPlayerId = lastPlayerId;
        this.lastPlayedCards = lastPlayedCards != null ? new ArrayList<>(lastPlayedCards) : new ArrayList<>();
        this.handsCount = handsCount != null ? new HashMap<>(handsCount) : new HashMap<>();
        this.landlordId = landlordId;
        this.landlordCards = landlordCards != null ? new ArrayList<>(landlordCards) : new ArrayList<>();
        this.playerNames = playerNames != null ? new HashMap<>(playerNames) : new HashMap<>();
        this.baseBid = baseBid;
        this.scoreMultiplier = scoreMultiplier;
    }

    public int getVersion() { return version; }

    public Map<String, Object> toFullPayload() {
        Map<String, Object> payload = new HashMap<>();
        payload.put("version", version);
        payload.put("gameState", gameState);
        payload.put("currentPlayerId", currentPlayerId);
        payload.put("lastPlayerId", lastPlayerId);
        payload.put("lastPlayedCards", lastPlayedCards);
        payload.put("handsCount", handsCount);
        payload.put("landlordId", landlordId);
        payload.put("landlordCards", landlordCards);
        payload.put("playerNames", playerNames);
        payload.put("baseBid", baseBid);
        payload.put("scoreMultiplier", scoreMultiplier);
        return payload;
    }

    public static Map<String, Object> computeDiff(GameStateSnapshot prev, GameStateSnapshot curr) {
        if (prev == null || prev.getVersion() == 0) {
            return curr.toFullPayload();
        }

        Map<String, Object> diff = new HashMap<>();
        diff.put("fromVersion", prev.getVersion());
        diff.put("toVersion", curr.getVersion());

        if (!Objects.equals(prev.gameState, curr.gameState)) {
            diff.put("gameState", curr.gameState);
        }
        if (!Objects.equals(prev.currentPlayerId, curr.currentPlayerId)) {
            diff.put("currentPlayerId", curr.currentPlayerId);
        }
        if (!Objects.equals(prev.lastPlayerId, curr.lastPlayerId)) {
            diff.put("lastPlayerId", curr.lastPlayerId);
        }
        if (!cardListsEqual(prev.lastPlayedCards, curr.lastPlayedCards)) {
            diff.put("lastPlayedCards", curr.lastPlayedCards);
        }
        if (!prev.handsCount.equals(curr.handsCount)) {
            Map<String, Integer> handsDiff = new HashMap<>(curr.handsCount);
            for (Map.Entry<String, Integer> entry : prev.handsCount.entrySet()) {
                if (entry.getValue().equals(curr.handsCount.get(entry.getKey()))) {
                    handsDiff.remove(entry.getKey());
                }
            }
            if (!handsDiff.isEmpty()) {
                diff.put("handsCount", handsDiff);
            }
        }
        if (!Objects.equals(prev.landlordId, curr.landlordId)) {
            diff.put("landlordId", curr.landlordId);
        }
        if (!cardListsEqual(prev.landlordCards, curr.landlordCards)) {
            diff.put("landlordCards", curr.landlordCards);
        }
        if (!prev.playerNames.equals(curr.playerNames)) {
            Map<String, String> namesDiff = new HashMap<>(curr.playerNames);
            for (Map.Entry<String, String> entry : prev.playerNames.entrySet()) {
                if (entry.getValue().equals(curr.playerNames.get(entry.getKey()))) {
                    namesDiff.remove(entry.getKey());
                }
            }
            if (!namesDiff.isEmpty()) {
                diff.put("playerNames", namesDiff);
            }
        }
        if (prev.baseBid != curr.baseBid) {
            diff.put("baseBid", curr.baseBid);
        }
        if (prev.scoreMultiplier != curr.scoreMultiplier) {
            diff.put("scoreMultiplier", curr.scoreMultiplier);
        }

        return diff;
    }

    private static boolean cardListsEqual(List<Card> a, List<Card> b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) != b.get(i)) return false;
        }
        return true;
    }

    public Message toFullMessage() {
        return new Message(MessageType.GAME_STATE_FULL, toFullPayload());
    }

    public static Message toDiffMessage(Map<String, Object> diff) {
        return new Message(MessageType.GAME_STATE_DIFF, diff);
    }
}
