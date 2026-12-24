package com.skarm.launcher.bootstrap;

import com.threerings.getdown.data.EnvConfig;
import com.threerings.getdown.launcher.Getdown;
import com.threerings.getdown.launcher.RotatingBackgrounds;

import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Getdown without the forked child JVM or Swing UI. */
public final class HeadlessGetdown extends Getdown {

    private final CountDownLatch done = new CountDownLatch(1);
    private volatile boolean launchRequested = false;
    private volatile Integer exitCode = null;
    private volatile String failure = null;

    public HeadlessGetdown(EnvConfig envc) {
        super(envc);
    }

    /**
     * There is no proxy dialog to offer, so never give up here: getdown reads a pruned version's 403 as "proxy needed",
     * and its 5 s probe fails slow networks that the download's own timeouts would carry.
     */
    @Override
    protected boolean detectProxy() {
        try {
            super.detectProxy();
        } catch (IOException e) {
            System.err.println("[HeadlessGetdown] proxy probe failed, carrying on: " + e);
        }
        return true;
    }

    /** Getdown ends up here on a 403 and returns to wait for the user; fail instead of stalling. */
    @Override
    protected void requestProxyInfo(boolean reinit) {
        fail("The update server refused the download (HTTP 403 or 407).");
    }

    /** System.nanoTime() of the last status or percent. */
    private volatile long lastActivityNanos = System.nanoTime();

    public boolean awaitCompletion(long timeout, TimeUnit unit) throws InterruptedException {
        return done.await(timeout, unit);
    }

    /**
     * Gives up after {@code stallMillis} of silence, not a fixed cap (too short for a slow first download, no help
     * when getdown wedges early); getdown reports progress many times a second while working. False if stalled.
     */
    public boolean awaitCompletionUnlessStalled(long stallMillis) throws InterruptedException {
        while (!done.await(5, TimeUnit.SECONDS)) {
            if (idleMillis() > stallMillis) return false;
        }
        return true;
    }

    long idleMillis() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastActivityNanos);
    }

    public boolean wasLaunchRequested() { return launchRequested; }

    public Integer exitCode() { return exitCode; }

    /** What getdown's own {@code fail} reported (a failed download, digest or write), readable; null if it did not fail. */
    public String failure() { return failure; }

    /** A slow network ("Read timed out", "Connect timed out"), which a second try often gets past. */
    public boolean timedOut() {
        return failure != null && failure.contains("timed out");
    }

    /** Releases gettingdown.lock as the real launch() does (Getdown.java:776); idempotent. Held for the JVM's life, it makes the game's bundled getdown die with MultipleGetdownRunning. */
    public void releaseLock() {
        try {
            _app.releaseLock();
        } catch (Throwable t) {
            System.err.println("[HeadlessGetdown] releaseLock failed:");
            t.printStackTrace();
        }
    }

    @Override
    protected void launch() {
        releaseLock();
        launchRequested = true;
        done.countDown();
    }

    @Override
    protected void exit(int code) {
        exitCode = code;
        releaseLock();
        done.countDown();
        // No throw: the caller reads getdown's exit code.
    }

    /** Getdown's fail(String) only marks it dead and shows the message; it never calls exit() or launch(), so wake the waiter here. */
    @Override
    protected void fail(String message) {
        super.fail(message);
        failure = readable(message);
        releaseLock();
        done.countDown();
    }

    private static String readable(String message) {
        if (message == null || message.isEmpty()) return "unknown error";
        try {
            return (MSGS != null) ? MSGS.getString(message) : message;
        } catch (java.util.MissingResourceException e) {
            return message;
        }
    }

    @Override
    protected Container createContainer() {
        return new Container();
    }

    @Override
    protected void configureContainer() { /* no-op */ }

    @Override
    protected void showContainer() { /* no-op */ }

    @Override
    protected void disposeContainer() { /* no-op */ }

    @Override
    protected void showDocument(String url) {
        System.out.println("[HeadlessGetdown] showDocument suppressed: " + url);
    }

    /** The inherited _msgs loads lazily during UI init, so early keys (m.detecting_proxy) would forward untranslated. */
    private static final java.util.ResourceBundle MSGS = loadMsgs();

    private static java.util.ResourceBundle loadMsgs() {
        try {
            return java.util.ResourceBundle.getBundle("com.threerings.getdown.messages");
        } catch (Throwable t) {
            System.err.println("[HeadlessGetdown] could not load message bundle: " + t);
            return null;
        }
    }

    /** Progress-only ticks (null message) reuse it. */
    private volatile String lastText;

    /** Coalesces getdown's many same-value ticks. */
    private volatile String lastForwarded;

    /** Silent mode (-Dsilent=launch) drops these before updateStatus, so tap here; this path also carries percent. */
    @Override
    protected void setStatusAsync(String message, int percent, long remaining, boolean createUI) {
        forwardStatus(message, percent);
    }

    /** Used by paths that bypass setStatusAsync (proxy detection); no percent. */
    @Override
    public void updateStatus(String message) {
        forwardStatus(message, -1);
    }

    /** Best-effort: overlay plumbing must never derail the update. */
    private void forwardStatus(String message, int percent) {
        lastActivityNanos = System.nanoTime();
        String text;
        if (message != null && !message.isEmpty()) {
            try {
                text = (MSGS != null) ? MSGS.getString(message) : message;
            } catch (java.util.MissingResourceException e) {
                text = message; // already plain text, not a key
            }
            lastText = text;
        } else {
            text = lastText; // progress-only tick; keep the current phase text
        }
        if (text == null) return; // nothing meaningful to show yet
        if (percent >= 0) text = text + "  " + percent + "%";

        // Tens of thousands of identical "Validating 90%" ticks: forward only changes to spare the JNI round-trip.
        if (text.equals(lastForwarded)) return;
        lastForwarded = text;

        System.out.println("[HeadlessGetdown] status: key=" + message
            + " pct=" + percent + " -> " + text);
        try {
            SkBootstrap.nativeLaunchStatus(text);
        } catch (Throwable t) {
            // boot overlay is best-effort; never let it break getdown
        }
    }

    @Override
    public BufferedImage loadImage(String path) {
        return null;
    }

    @Override
    protected RotatingBackgrounds getBackground() {
        return null;
    }
}
