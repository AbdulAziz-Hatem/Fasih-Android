/* Copyright (C) 2021, 2022  Olga Yakovleva <olga@rhvoice.org> */

/* This program is free software: you can redistribute it and/or modify */
/* it under the terms of the GNU Lesser General Public License as published by */
/* the Free Software Foundation, either version 3 of the License, or */
/* (at your option) any later version. */

/* This program is distributed in the hope that it will be useful, */
/* but WITHOUT ANY WARRANTY; without even the implied warranty of */
/* MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the */
/* GNU Lesser General Public License for more details. */

/* You should have received a copy of the GNU Lesser General Public License */
/* along with this program.  If not, see <https://www.gnu.org/licenses/>. */

package org.pbt.fasih;

import android.content.Context;
import android.util.Log;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.work.WorkManager;

import com.google.common.io.CharStreams;
import com.squareup.moshi.JsonAdapter;
import com.squareup.moshi.Moshi;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.time.Instant;

/**
 * The bundled package directory (res/raw/packages.json). Fasih installs its voices from its own
 * catalogue, so the directory is only read for voice metadata such as accent country codes; it is
 * never fetched from the RHVoice server and needs no engine instance of its own.
 */
final class Repository {
    private static final String TAG = "Fasih.Repository";
    /** Periodic refresh scheduled by earlier versions; cancelled on start. */
    private static final String LEGACY_REFRESH_WORK = "dir.packages.rhvoice.org";

    private static volatile Repository instance;
    private static volatile Context appContext;

    private final Context context;
    private final PackageDirectory pkgDir;
    private final MutableLiveData<PackageDirectory> pkgDirLiveData = new MutableLiveData<>();

    private Repository(Context context) {
        this.context = context;
        pkgDir = loadBundled();
        if (pkgDir != null) {
            pkgDirLiveData.postValue(pkgDir);
        }
    }

    /** Remembers the application context; cheap enough for the main thread. */
    public static void initialize(Context context) {
        if (context != null && appContext == null) {
            appContext = context.getApplicationContext();
        }
    }

    /** Background part of start-up: parses the directory, installs the CA file, drops old work. */
    public static void preload(Context context) {
        initialize(context);
        Repository repo = get();
        if (repo == null) {
            return;
        }
        repo.installCerts();
        try {
            WorkManager.getInstance(repo.context).cancelUniqueWork(LEGACY_REFRESH_WORK);
        } catch (Throwable t) {
            Log.w(TAG, "Could not cancel the old directory refresh", t);
        }
    }

    /** The repository, loaded on first use; null only before {@link #initialize}. */
    public static Repository get() {
        Repository repo = instance;
        if (repo != null) {
            return repo;
        }
        Context context = appContext;
        if (context == null) {
            return null;
        }
        synchronized (Repository.class) {
            if (instance == null) {
                instance = new Repository(context);
            }
            return instance;
        }
    }

    public PackageDirectory getPackageDirectory() {
        return pkgDir;
    }

    public DataManager createDataManager() {
        DataManager dm = new DataManager();
        dm.setPackageDirectory(pkgDir);
        return dm;
    }

    public LiveData<PackageDirectory> getPackageDirectoryLiveData() {
        return pkgDirLiveData;
    }

    private PackageDirectory loadBundled() {
        try (InputStreamReader reader = new InputStreamReader(
                context.getResources().openRawResource(R.raw.packages), "utf-8")) {
            Moshi moshi = new Moshi.Builder().build();
            JsonAdapter<PackageDirectory> adapter = moshi.adapter(PackageDirectory.class).nonNull();
            PackageDirectory dir = adapter.fromJson(CharStreams.toString(reader));
            dir.nextUpdateTime = Instant.MAX;
            dir.index();
            return dir;
        } catch (Exception e) {
            Log.e(TAG, "Could not read the bundled package directory", e);
            return null;
        }
    }

    /** Copies the bundled CA list where the native package client looks for it. */
    private void installCerts() {
        File file = new File(new File(PackageClient.getPath(context)), "cacert.pem");
        File tmp = new File(file.getPath() + ".tmp");
        try (InputStream in = context.getResources().openRawResource(R.raw.cacert);
             FileOutputStream out = new FileOutputStream(tmp)) {
            DataPack.copyBytes(in, out, null);
        } catch (IOException e) {
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(file)) {
            tmp.delete();
        }
    }
}
