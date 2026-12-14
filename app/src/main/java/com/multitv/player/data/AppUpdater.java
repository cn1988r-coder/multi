package com.multitv.player.data;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import com.multitv.player.R;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Atualizador interno: consulta a última release do repositório
 * cn1988r-coder/multi no GitHub (JSON público, sem token) e, se houver
 * versão mais nova, oferece baixar e instalar por cima — mesma
 * assinatura de sempre, então login, catálogo e posições ficam.
 *
 * Regras de comportamento:
 *  - na abertura do app: no máximo 1 consulta a cada 6 horas, e
 *    qualquer falha é SILENCIOSA (nada de erro na cara do usuário);
 *  - no botão dos Ajustes: sempre consulta e sempre responde
 *    ("versão mais recente" ou um erro curto);
 *  - a instalação usa o instalador do sistema via FileProvider; no
 *    Android 8+, se o app ainda não tem a permissão de instalar,
 *    leva o usuário à tela do sistema que libera e RETOMA sozinho
 *    quando ele volta (ver resumePendingInstall, chamado no onResume
 *    de todas as telas pela BaseActivity).
 */
public final class AppUpdater {

    public static final String LATEST_URL =
        "https://api.github.com/repos/cn1988r-coder/multi/releases/latest";
    private static final long CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L;
    private static final String PREFS = "updater";
    private static final String K_LAST_CHECK = "last_check_ms";
    private static final String K_PENDING_APK = "pending_apk";

    private AppUpdater() { }

    /** Resposta da checagem manual (botão nos Ajustes). */
    public interface ManualCallback {
        void onUpToDate();
        void onError(String message);
    }

    // ================= entrada =================

    /** Checagem da abertura: respeita o cache de 6h e nunca mostra erro. */
    public static void checkOnOpen(Activity activity) {
        SharedPreferences sp = prefs(activity);
        long last = sp.getLong(K_LAST_CHECK, 0L);
        if (System.currentTimeMillis() - last < CHECK_INTERVAL_MS) return;
        sp.edit().putLong(K_LAST_CHECK, System.currentTimeMillis()).apply();
        runCheck(activity, null);
    }

    /** Checagem manual: ignora o cache (mas o atualiza) e sempre responde. */
    public static void checkManual(Activity activity, ManualCallback callback) {
        prefs(activity).edit()
            .putLong(K_LAST_CHECK, System.currentTimeMillis()).apply();
        runCheck(activity, callback);
    }

    /** Versão instalada (versionName), "" se não der pra ler. */
    public static String installedVersion(Activity activity) {
        try {
            PackageInfo pi = activity.getPackageManager()
                .getPackageInfo(activity.getPackageName(), 0);
            return pi.versionName != null ? pi.versionName : "";
        } catch (Exception e) {
            return "";
        }
    }

    // ================= checagem =================

    private static void runCheck(final Activity activity, final ManualCallback callback) {
        final String installed = installedVersion(activity);
        Thread t = new Thread(() -> {
            final UpdateInfo.Release release;
            try {
                String json = httpGet(LATEST_URL, installed);
                release = UpdateInfo.parseRelease(json);
            } catch (Throwable e) {
                if (callback != null) {
                    activity.runOnUiThread(() -> {
                        if (!activity.isFinishing() && !activity.isDestroyed()) {
                            callback.onError(
                                "Não foi possível verificar agora. Tente de novo mais tarde.");
                        }
                    });
                }
                return; // automático: silêncio
            }
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (release != null && UpdateInfo.isNewer(release.tag, installed)) {
                    showUpdateDialog(activity, release);
                } else if (callback != null) {
                    callback.onUpToDate();
                }
            });
        }, "multitv-update-check");
        t.setDaemon(true);
        t.start();
    }

    private static void showUpdateDialog(final Activity activity,
                                         final UpdateInfo.Release release) {
        new AlertDialog.Builder(activity)
            .setTitle("Nova versão " + release.version + " disponível")
            .setMessage("Quer atualizar agora? A nova versão é baixada e "
                + "instalada por cima desta — seu login, seu catálogo e "
                + "suas posições ficam como estão.")
            .setPositiveButton("Atualizar agora",
                (d, w) -> downloadAndInstall(activity, release))
            .setNegativeButton("Depois", null)
            .show();
    }

    // ================= download =================

    private static void downloadAndInstall(final Activity activity,
                                           final UpdateInfo.Release release) {
        View view = LayoutInflater.from(activity)
            .inflate(R.layout.dialog_update_progress, null);
        final TextView tvMsg = view.findViewById(R.id.tv_update_msg);
        final ProgressBar pb = view.findViewById(R.id.pb_update);
        final AlertDialog dialog = new AlertDialog.Builder(activity)
            .setTitle("Atualizando o MultiTV")
            .setView(view)
            .setCancelable(false)
            .create();
        dialog.show();

        Thread t = new Thread(() -> {
            File out = null;
            try {
                File dir = new File(activity.getCacheDir(), "updates");
                if (!dir.exists() && !dir.mkdirs()) throw new Exception("sem pasta");
                out = new File(dir, "multitv-update.apk");
                download(release.apkUrl, out, (done, total) ->
                    activity.runOnUiThread(() -> {
                        if (dialog.isShowing()) {
                            if (total > 0) {
                                pb.setIndeterminate(false);
                                pb.setProgress((int) Math.min(100, done * 100 / total));
                                tvMsg.setText("Baixando a atualização… "
                                    + (done / 1_000_000) + " de "
                                    + (total / 1_000_000) + " MB");
                            } else {
                                tvMsg.setText("Baixando a atualização… "
                                    + (done / 1_000_000) + " MB");
                            }
                        }
                    }));
            } catch (Throwable e) {
                out = null;
            }
            final File apk = out;
            activity.runOnUiThread(() -> {
                if (dialog.isShowing()) dialog.dismiss();
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (apk == null || !apk.exists() || apk.length() == 0) {
                    Toast.makeText(activity,
                        "Não foi possível baixar a atualização.",
                        Toast.LENGTH_LONG).show();
                    return;
                }
                install(activity, apk);
            });
        }, "multitv-update-download");
        t.setDaemon(true);
        t.start();
    }

    private interface Progress {
        void onProgress(long done, long total);
    }

    private static void download(String urlStr, File out, Progress progress)
            throws Exception {
        HttpURLConnection c = open(urlStr);
        try {
            int code = c.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new Exception("HTTP " + code);
            }
            long total = c.getContentLengthLong();
            try (InputStream in = c.getInputStream();
                 FileOutputStream fos = new FileOutputStream(out)) {
                byte[] buf = new byte[64 * 1024];
                long done = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                    done += n;
                    progress.onProgress(done, total);
                }
                fos.flush();
            }
        } finally {
            c.disconnect();
        }
    }

    // ================= instalação =================

    /**
     * Dispara a instalação do APK baixado. Sem a permissão de instalar
     * (Android 8+), guarda o caminho e abre a tela do sistema que
     * libera; o resumePendingInstall continua quando o usuário voltar.
     */
    public static void install(Activity activity, File apk) {
        if (Build.VERSION.SDK_INT >= 26
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            prefs(activity).edit()
                .putString(K_PENDING_APK, apk.getAbsolutePath()).apply();
            Toast.makeText(activity,
                "Libere \"instalar por este app\" na tela que vai abrir — "
                    + "depois volte que a instalação continua sozinha.",
                Toast.LENGTH_LONG).show();
            Intent it = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(it);
            return;
        }
        fireInstall(activity, apk);
    }

    /**
     * Chamado no onResume de todas as telas (BaseActivity): se ficou
     * uma instalação pendente e a permissão já foi liberada, dispara.
     * Se ainda não foi liberada, fica quieto (não reabre a tela do
     * sistema sem o usuário pedir).
     */
    public static void resumePendingInstall(Activity activity) {
        try {
            SharedPreferences sp = prefs(activity);
            String path = sp.getString(K_PENDING_APK, null);
            if (path == null) return;
            if (Build.VERSION.SDK_INT >= 26
                    && !activity.getPackageManager().canRequestPackageInstalls()) {
                return;
            }
            sp.edit().remove(K_PENDING_APK).apply();
            File apk = new File(path);
            if (apk.exists() && apk.length() > 0) fireInstall(activity, apk);
        } catch (Exception ignored) {
            // retomar a instalação nunca pode derrubar a tela
        }
    }

    private static void fireInstall(Activity activity, File apk) {
        Uri uri = FileProvider.getUriForFile(activity,
            activity.getPackageName() + ".fileprovider", apk);
        Intent it = new Intent(Intent.ACTION_VIEW);
        it.setDataAndType(uri, "application/vnd.android.package-archive");
        it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(it);
    }

    // ================= http =================

    private static HttpURLConnection open(String urlStr) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(30_000);
        c.setInstanceFollowRedirects(true);
        return c;
    }

    private static String httpGet(String urlStr, String installed) throws Exception {
        HttpURLConnection c = open(urlStr);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent",
            "MultiTV/" + (installed.isEmpty() ? "?" : installed));
        try {
            int code = c.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new Exception("HTTP " + code);
            }
            try (InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[32 * 1024];
                int n;
                int guard = 0;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (++guard > 64) throw new Exception("resposta grande demais");
                }
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }

    private static SharedPreferences prefs(Activity activity) {
        return activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE);
    }
}
