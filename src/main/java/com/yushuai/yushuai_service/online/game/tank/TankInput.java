package com.yushuai.yushuai_service.online.game.tank;

/** An intent, never a position, velocity, damage value or elapsed-time claim. */
public final class TankInput {
    public static final TankInput NONE = new TankInput("none", false);
    public final String direction;
    public final boolean fire;

    public TankInput(String direction, boolean fire) {
        if (!("none".equals(direction) || "up".equals(direction) || "right".equals(direction)
                || "down".equals(direction) || "left".equals(direction))) throw new IllegalArgumentException("Invalid tank direction");
        this.direction = direction; this.fire = fire;
    }
}
