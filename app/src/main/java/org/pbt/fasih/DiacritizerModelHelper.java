package org.pbt.fasih;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.util.Log;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import com.planetblindtech.barq.barq;

public final class DiacritizerModelHelper {
    public static final String MODEL_BARQ = "barq";
    public static final String MODEL_RAWI = "rawi";
    public static final String PREF_DIACRITIZER_MODEL = "diacritizer_model";
    private static final String TAG = "ArabicDiacritizer";

    private DiacritizerModelHelper() {
    }

    /** The diacritizer in use: the one chosen in the settings. */
    public static String getSelectedModel(Context context) {
        return getChosenModel(context);
    }

    /** The model chosen in the settings. */
    public static String getChosenModel(Context context) {
        if (context == null) {
            return MODEL_RAWI;
        }
        try {
            Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            String model = PreferenceManager.getDefaultSharedPreferences(app).getString(PREF_DIACRITIZER_MODEL, MODEL_RAWI);
            return model != null && MODEL_BARQ.equalsIgnoreCase(model.trim()) ? MODEL_BARQ : MODEL_RAWI;
        } catch (Throwable t) {
            return MODEL_RAWI;
        }
    }

    public static boolean isBarqSelected(Context context) {
        return MODEL_BARQ.equals(getSelectedModel(context));
    }

    /** Cache keys include the model, so switching models does not reuse the other model's output. */
    public static String makeCacheKey(Context context, String text) {
        return getSelectedModel(context) + ":" + text;
    }

    /** Binds the Rawi / Barq picker (position 0 is Rawi, 1 is Barq). */
    public static void setupModelSpinner(final Activity activity, final Spinner spinner, int rawiLabel, int barqLabel) {
        if (activity == null || spinner == null) {
            return;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item,
                new String[]{activity.getString(rawiLabel), activity.getString(barqLabel)});
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setOnItemSelectedListener(null);
        spinner.setAdapter(adapter);
        spinner.setSelection(MODEL_BARQ.equals(getChosenModel(activity)) ? 1 : 0, false);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                String model = position == 1 ? MODEL_BARQ : MODEL_RAWI;
                try {
                    SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
                    if (!model.equalsIgnoreCase(prefs.getString(PREF_DIACRITIZER_MODEL, MODEL_RAWI))) {
                        prefs.edit().putString(PREF_DIACRITIZER_MODEL, model).apply();
                        PreprocessingSettingsHelper.notifyChange(activity);
                    }
                } catch (Throwable ignored) {
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    public static barq loadBarq(Context context) {
        if (context == null) {
            return null;
        }
        try {
            if (context.getApplicationContext() != null) {
                context = context.getApplicationContext();
            }
            barq engine = barq.fromAssets(context);
            if (engine != null && engine.isOpen()) {
                Log.i(TAG, "Barq Diacritizer loaded successfully (vocab=" + engine.getVocabSize() + ", neural=" + engine.hasNeuralIrab() + ")");
                return engine;
            }
        } catch (Throwable t) {
            Log.e(TAG, "Error loading Barq diacritizer", t);
        }
        return null;
    }

    public static void closeBarq(barq engine) {
        if (engine != null) {
            try {
                engine.close();
            } catch (Throwable t) {
                Log.w(TAG, "Error releasing Barq resources", t);
            }
        }
    }

    public static boolean isBarqOpen(barq engine) {
        if (engine != null) {
            try {
                return engine.isOpen();
            } catch (Throwable t) {
                return false;
            }
        }
        return false;
    }

    public static String diacritizeBarq(barq engine, String text) {
        if (engine == null || text == null || text.isEmpty()) {
            return null;
        }
        try {
            return engine.diacritize(text);
        } catch (Throwable t) {
            Log.e(TAG, "Error during Barq diacritization", t);
            return null;
        }
    }
}
