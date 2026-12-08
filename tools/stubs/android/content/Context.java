package android.content;
/** Desktop stub: only what StockfishEngine needs. */
public class Context {
    public static java.io.File nativeDir, filesDir;
    public android.content.pm.ApplicationInfo getApplicationInfo() {
        android.content.pm.ApplicationInfo ai = new android.content.pm.ApplicationInfo();
        ai.nativeLibraryDir = nativeDir.getAbsolutePath();
        return ai;
    }
    public java.io.File getFilesDir() { return filesDir; }
}
