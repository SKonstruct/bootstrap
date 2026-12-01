package com.skarm.launcher.bootstrap;

import co.frenchpress.CredentialPrompt;

import java.lang.reflect.Method;

/**
 * Shows the Steam sign-in QR code and the optional password forms through the host UI; nothing here blocks.
 * Selected by -Dfrenchpress.credentialPrompt. Password natives are looked up one by one: a host without them
 * just does not offer the form.
 *
 * <p>Loaded by SK's loader, but the host registered SkBootstrap's natives on the system-classpath copy, a
 * distinct Class. A direct call would hit the unregistered copy (UnsatisfiedLinkError), so reflect onto the
 * system-loader one; Strings and primitives cross the loader boundary cleanly.
 */
public final class NativeBridgePrompt implements CredentialPrompt {

  private final Method nativeShowSignIn;      // (String, String) -> void, null if unavailable
  private final Method nativeHideSignIn;      // () -> void
  private final Method nativeSignInCancelled; // () -> boolean

  private final Method nativeShowForm;            // (String, String, boolean) -> void
  private final Method nativePasswordRequested;   // () -> boolean
  private final Method nativeTakeCredentials;     // () -> String "username\npassword" or null
  private final Method nativeTakeGuardCode;       // () -> String or null

  /** Set once a password native fails, so the poll goes quiet. */
  private volatile boolean passwordBroken;

  public NativeBridgePrompt () {
    this(lookup("nativeShowSignIn", String.class, String.class),
         lookup("nativeHideSignIn"),
         lookup("nativeSignInCancelled"),
         lookup("nativeShowSignInForm", String.class, String.class, boolean.class),
         lookup("nativeSignInPasswordRequested"),
         lookup("nativeTakeSignInCredentials"),
         lookup("nativeTakeSignInGuardCode"));
  }

  NativeBridgePrompt (Method show, Method hide, Method cancelled) {
    this(show, hide, cancelled, null, null, null, null);
  }

  NativeBridgePrompt (Method show, Method hide, Method cancelled, Method showForm,
      Method passwordRequested, Method takeCredentials, Method takeGuardCode) {
    this.nativeShowSignIn = show;
    this.nativeHideSignIn = hide;
    this.nativeSignInCancelled = cancelled;
    this.nativeShowForm = showForm;
    this.nativePasswordRequested = passwordRequested;
    this.nativeTakeCredentials = takeCredentials;
    this.nativeTakeGuardCode = takeGuardCode;
  }

  @Override public void showSignIn (String challengeUrl, String qrModules) {
    invoke(nativeShowSignIn, challengeUrl, qrModules);
  }

  @Override public void hideSignIn () {
    invoke(nativeHideSignIn);
  }

  /** Nobody can see the code or cancel it: report a cancel so the launch continues with a web account. */
  @Override public boolean isSignInCancelled () {
    if (nativeSignInCancelled == null) return true;
    try {
      return (Boolean) nativeSignInCancelled.invoke(null);
    } catch (Throwable t) {
      System.err.println("[frenchpress] NativeBridgePrompt cancel poll failed: " + t);
      return true;
    }
  }

  @Override public boolean isPasswordSignInRequested () {
    Object requested = pollPassword(nativePasswordRequested);
    return requested instanceof Boolean && (Boolean) requested;
  }

  @Override public void showCredentialsForm (String failure) {
    invokePassword(nativeShowForm, "credentials", failure, false);
  }

  @Override public String[] takeCredentials () {
    Object packed = pollPassword(nativeTakeCredentials);
    if (!(packed instanceof String)) return null;
    // A single-line field cannot hold a newline, so the first one is the separator.
    String s = (String) packed;
    int split = s.indexOf('\n');
    return split < 0 ? null : new String[] { s.substring(0, split), s.substring(split + 1) };
  }

  @Override public void showGuardCodeForm (boolean emailCode, String emailHint, boolean wrong) {
    invokePassword(nativeShowForm, emailCode ? "guard-email" : "guard-device", emailHint, wrong);
  }

  @Override public String takeGuardCode () {
    Object code = pollPassword(nativeTakeGuardCode);
    return code instanceof String ? (String) code : null;
  }

  private Object pollPassword (Method m) {
    if (m == null || passwordBroken) return null;
    try {
      return m.invoke(null);
    } catch (Throwable t) {
      passwordBroken = true;
      System.err.println("[frenchpress] NativeBridgePrompt: the username/password sign-in is not "
          + "available (" + t + "); the QR code still works");
      return null;
    }
  }

  private void invokePassword (Method m, Object... args) {
    if (m == null || passwordBroken) return;
    try {
      m.invoke(null, args);
    } catch (Throwable t) {
      passwordBroken = true;
      System.err.println("[frenchpress] NativeBridgePrompt: the username/password form could not "
          + "be shown (" + t + ")");
    }
  }

  private static Method lookup (String name, Class<?>... params) {
    try {
      // The registered SkBootstrap lives on the system classpath, not in SK's loader.
      Class<?> sysBoot = Class.forName("com.skarm.launcher.bootstrap.SkBootstrap",
          false, ClassLoader.getSystemClassLoader());
      Method m = sysBoot.getDeclaredMethod(name, params);
      m.setAccessible(true);
      return m;
    } catch (Throwable t) {
      System.err.println("[frenchpress] NativeBridgePrompt: native " + name + " unavailable ("
          + t + ")");
      return null;
    }
  }

  private static void invoke (Method m, Object... args) {
    if (m == null) return;
    try {
      m.invoke(null, args);
    } catch (Throwable t) {
      System.err.println("[frenchpress] NativeBridgePrompt native call failed: " + t);
    }
  }
}
