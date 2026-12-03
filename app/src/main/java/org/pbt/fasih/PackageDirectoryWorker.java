/* Copyright (C) 2021  Olga Yakovleva <olga@rhvoice.org> */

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

import androidx.work.ListenableWorker;
import androidx.work.WorkerParameters;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

public final class PackageDirectoryWorker extends ListenableWorker {
    public PackageDirectoryWorker(Context context, WorkerParameters params) {
        super(context, params);
    }

    /** Left from the old periodic refresh; the directory is bundled now, so there is nothing to do. */
    @Override
    public ListenableFuture<ListenableWorker.Result> startWork() {
        return Futures.immediateFuture(Result.success());
    }
}
