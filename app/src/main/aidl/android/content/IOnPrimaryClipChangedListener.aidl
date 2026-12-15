// Mirror of the framework's hidden AIDL so we can implement the listener.
// At runtime the boot classpath copy is used (same descriptor and layout).
package android.content;

oneway interface IOnPrimaryClipChangedListener {
    void dispatchPrimaryClipChanged();
}
