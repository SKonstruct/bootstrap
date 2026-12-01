package org.lwjgl.glfw;

import org.lwjgl.system.Callback;
import org.lwjgl.system.NativeResource;

// Base for the shadowed GLFW callbacks. org.lwjgl.system.Callback builds an FFM upcall stub, which crashes on the
// AngelAuraMC mirror-mapped code cache (SIGBUS in UpcallLinker::make_upcall_stub). GLFW is fully shadowed
// (GLFW.java), so nothing calls the stubs: store the Java callback and invoke it directly.
abstract class SKGLFWCallbackBase implements NativeResource {
    public long address() { return 0L; }

    public Callback.Descriptor getDescriptor() { return null; }

    @Override
    public void free() {}
}
