package com.yushuai.yushuai_service.online.game.tank;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Immutable terminal result. Internal JS-compatible winners and public protocol ties are deliberately distinct. */
public final class TankResult {
    public final String status = "finished";
    public final String reason, outcome, winnerPlayerId;
    public final List<String> winnerPlayerIds, tiedPlayerIds;
    public final List<Score> scores;

    TankResult(TankRuleContract.Settlement settled, List<TankRuleContract.PlayerLife> players) {
        if (!"finished".equals(settled.status)) throw new IllegalArgumentException("Expected terminal settlement");
        reason = settled.reason; outcome = settled.outcome;
        winnerPlayerIds = Collections.unmodifiableList(new ArrayList<>(settled.winnerPlayerIds));
        winnerPlayerId = winnerPlayerIds.isEmpty() ? null : winnerPlayerIds.get(0);
        List<Score> values = new ArrayList<>();
        List<String> ties = new ArrayList<>();
        int highest = 0;
        for (TankRuleContract.PlayerLife player : players) highest = Math.max(highest, player.hp);
        for (TankRuleContract.PlayerLife player : players) {
            values.add(new Score(player.playerId, player.hp));
            if (winnerPlayerId == null && ("no_survivors".equals(reason) || ("timeout".equals(reason) && player.hp == highest))) ties.add(player.playerId);
        }
        scores = Collections.unmodifiableList(values); tiedPlayerIds = Collections.unmodifiableList(ties);
    }

    public static final class Score {
        public final String playerId;
        public final int hp;
        private Score(String playerId, int hp) { this.playerId = playerId; this.hp = hp; }
    }
}
