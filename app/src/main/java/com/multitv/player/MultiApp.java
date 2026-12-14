package com.multitv.player;

import android.app.Application;
import android.util.Log;

/**
 * Escudo de processo (1.3): instala um tratador global de exceções
 * não capturadas. Erro na thread principal segue pro tratador do
 * sistema (comportamento normal do Android). Erro numa thread de
 * FUNDO — que na 1.2 derrubava o processo inteiro e o Carlos via "o
 * app fechou sozinho" — é registrado e engolido: a tarefa morre,
 * o app fica de pé. Não é correção de causa (as causas prováveis
 * foram corrigidas nos pontos: cache com teto, decode protegido,
 * capturas alargadas pra Throwable); é a última linha de defesa.
 */
public class MultiApp extends Application {

    private static final String TAG = "MultiApp";

    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler system =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            boolean mainThread = thread == android.os.Looper.getMainLooper().getThread();
            if (mainThread) {
                if (system != null) system.uncaughtException(thread, error);
            } else {
                Log.e(TAG, "Exceção engolida em thread de fundo: " + thread.getName(), error);
            }
        });
    }
}
