package com.sam.bouncer.call;

import android.view.View;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ViewTreeLifecycleOwner;
import androidx.savedstate.SavedStateRegistryOwner;
import androidx.savedstate.ViewTreeSavedStateRegistryOwner;

/**
 * The ViewTree owner setters are Kotlin-internal in the lifecycle and
 * savedstate libraries, so Kotlin code in this project cannot reference
 * them. Java sees the same bytecode as plain public classes, so this
 * shim is the bridge the warning card's ComposeView needs: an overlay
 * window has no Activity to provide the owners.
 */
final class OverlayOwners {
    private OverlayOwners() {}

    static void attach(View view, LifecycleOwner lifecycle, SavedStateRegistryOwner savedState) {
        ViewTreeLifecycleOwner.set(view, lifecycle);
        ViewTreeSavedStateRegistryOwner.set(view, savedState);
    }
}
