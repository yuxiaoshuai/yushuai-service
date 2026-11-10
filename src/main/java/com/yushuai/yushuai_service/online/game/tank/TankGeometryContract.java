package com.yushuai.yushuai_service.online.game.tank;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/** Integer geometry shared by data contract, not a Java game loop or network authority adapter. */
public final class TankGeometryContract {
    public static final int MAX_GEOMETRY_UNITS = 2000000;

    private TankGeometryContract() { }

    /** Boxes only overlap when they share positive area; touching edges do not overlap. */
    public static boolean overlaps(Rect a, Rect b) {
        require(a != null && b != null, "Expected rectangles");
        return a.x < b.right() && a.right() > b.x && a.y < b.bottom() && a.bottom() > b.y;
    }

    /**
     * Continuous axis-aligned sweep. Contact at the ending point counts for a projectile.
     * Reduced fractions avoid rounding: bounded products fit both JS safe integers and Java long.
     */
    public static Fraction sweepAabb(Rect moving, int dx, int dy, Rect target) {
        require(moving != null && target != null, "Expected rectangles");
        bounded(dx); bounded(dy);
        require(dx == 0 || dy == 0, "Only axis-aligned movement is allowed");
        new Rect(moving.x + dx, moving.y + dy, moving.width, moving.height);
        if (overlaps(moving, target)) return new Fraction(0, 1);
        if (dx != 0) {
            if (moving.y >= target.bottom() || moving.bottom() <= target.y) return null;
            if (dx > 0 && moving.right() <= target.x) return contact(target.x - moving.right(), dx);
            if (dx < 0 && moving.x >= target.right()) return contact(moving.x - target.right(), -dx);
        } else if (dy != 0) {
            if (moving.x >= target.right() || moving.right() <= target.x) return null;
            if (dy > 0 && moving.bottom() <= target.y) return contact(target.y - moving.bottom(), dy);
            if (dy < 0 && moving.y >= target.bottom()) return contact(moving.y - target.bottom(), -dy);
        }
        return null;
    }

    private static Fraction contact(int distance, int travel) {
        return distance <= travel ? new Fraction(distance, travel) : null;
    }

    /** Tanks reject the entire step before contact, while an endpoint that only touches is allowed. */
    public static boolean canMove(Rect moving, int dx, int dy, List<Rect> obstacles, Rect bounds) {
        require(moving != null && obstacles != null && bounds != null, "Expected movement, obstacles and bounds");
        bounded(dx); bounded(dy);
        require(dx == 0 || dy == 0, "Only axis-aligned movement is allowed");
        Rect end = new Rect(moving.x + dx, moving.y + dy, moving.width, moving.height);
        for (Rect obstacle : obstacles) require(obstacle != null, "Expected obstacle rectangle");
        if (end.x < bounds.x || end.y < bounds.y || end.right() > bounds.right() || end.bottom() > bounds.bottom()) return false;
        for (Rect obstacle : obstacles) {
            Fraction contact = sweepAabb(moving, dx, dy, obstacle);
            if (contact != null && contact.numerator < contact.denominator) return false;
        }
        return true;
    }

    /** Candidate order does not decide hits: time, wall before tank, then tileId/seat key. */
    public static Collision firstCollision(Rect moving, int dx, int dy, List<Candidate> candidates) {
        require(moving != null && candidates != null, "Expected movement and candidates");
        bounded(dx); bounded(dy);
        require(dx == 0 || dy == 0, "Only axis-aligned movement is allowed");
        new Rect(moving.x + dx, moving.y + dy, moving.width, moving.height);
        Set<String> keys = new HashSet<>();
        Collision first = null;
        for (Candidate candidate : candidates) {
            require(candidate != null && keys.add(candidate.kind + ":" + candidate.key), "Duplicate collision candidate");
            Fraction time = sweepAabb(moving, dx, dy, candidate.rect);
            if (time == null) continue;
            Collision next = new Collision(candidate.kind, candidate.key, time);
            if (first == null || earlier(next, first)) first = next;
        }
        return first;
    }

    private static boolean earlier(Collision next, Collision first) {
        long left = (long) next.time.numerator * first.time.denominator;
        long right = (long) first.time.numerator * next.time.denominator;
        if (left != right) return left < right;
        if (!next.kind.equals(first.kind)) return "wall".equals(next.kind);
        return next.key < first.key;
    }

    public static Rect readRect(JsonNode value) {
        fields(value, "x", "y", "width", "height");
        return new Rect(integer(value.get("x")), integer(value.get("y")), integer(value.get("width")), integer(value.get("height")));
    }

    public static Candidate readCandidate(JsonNode value) {
        fields(value, "kind", "key", "rect");
        require(value.get("kind").isTextual(), "Expected candidate kind");
        return new Candidate(value.get("kind").textValue(), integer(value.get("key")), readRect(value.get("rect")));
    }

    static int integer(JsonNode value) { return TankRuleContract.readInteger(value); }

    static void fields(JsonNode value, String... names) {
        require(value != null && value.isObject(), "Expected object");
        Set<String> expected = new HashSet<>();
        for (String name : names) { expected.add(name); require(value.has(name), "Missing field"); }
        Iterator<String> actual = value.fieldNames();
        while (actual.hasNext()) require(expected.contains(actual.next()), "Unexpected field");
    }

    static void require(boolean accepted, String message) {
        if (!accepted) throw new IllegalArgumentException(message);
    }

    private static void bounded(int value) {
        require(value >= -MAX_GEOMETRY_UNITS && value <= MAX_GEOMETRY_UNITS, "Geometry exceeds integer bound");
    }

    public static final class Rect {
        public final int x, y, width, height;
        public Rect(int x, int y, int width, int height) {
            bounded(x); bounded(y);
            require(width > 0 && width <= MAX_GEOMETRY_UNITS && height > 0 && height <= MAX_GEOMETRY_UNITS, "Invalid rectangle dimensions");
            bounded(x + width); bounded(y + height);
            this.x = x; this.y = y; this.width = width; this.height = height;
        }
        public int right() { return x + width; }
        public int bottom() { return y + height; }
    }

    public static final class Fraction {
        public final int numerator, denominator;
        private Fraction(int numerator, int denominator) {
            int a = numerator, b = denominator;
            while (b != 0) { int remainder = a % b; a = b; b = remainder; }
            this.numerator = numerator / a; this.denominator = denominator / a;
        }
    }

    public static final class Candidate {
        public final String kind;
        public final int key;
        public final Rect rect;
        public Candidate(String kind, int key, Rect rect) {
            require("wall".equals(kind) || "tank".equals(kind), "Invalid collision kind");
            require(key >= 0 && key <= MAX_GEOMETRY_UNITS && rect != null, "Invalid collision candidate");
            this.kind = kind; this.key = key; this.rect = rect;
        }
    }

    public static final class Collision {
        public final String kind;
        public final int key;
        public final Fraction time;
        private Collision(String kind, int key, Fraction time) { this.kind = kind; this.key = key; this.time = time; }
    }
}
