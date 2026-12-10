/*
 * This file is part of FlyCat.
 *
 * FlyCat is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 *
 * Copyright (c)  YumeYucca 2025 - Present
 * Based on YumeBox by YumeYucca
 *
 */

package com.github.lmfirefly.flycat.runtime.service.android

import android.content.Intent
import android.net.VpnService
import com.github.lmfirefly.flycat.core.Global
import com.github.lmfirefly.flycat.core.appContextOrSelf
import com.github.lmfirefly.flycat.core.model.tunnel.RunMode
import com.github.lmfirefly.flycat.runtime.service.BaseService
import com.github.lmfirefly.flycat.runtime.service.RuntimeForegroundController
import com.github.lmfirefly.flycat.runtime.service.ServicePowerController
import com.github.lmfirefly.flycat.runtime.service.notification.ServiceNotificationManager
import com.github.lmfirefly.flycat.runtime.service.session.spec.SessionRuntimeSpecFactory
import com.github.lmfirefly.flycat.runtime.service.session.telemetry.RuntimeStartupLogStore
import com.github.lmfirefly.flycat.runtime.service.session.transport.VpnTunTransport
import com.github.lmfirefly.flycat.runtime.service.util.cancelAndJoinBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class TunService : VpnService(), CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.Default) {
    private val controller by lazy {
        RuntimeForegroundController(
            service = this,
            scope = this,
            mode = RunMode.VpnService,
            notificationConfig = ServiceNotificationManager.vpnConfig,
            logScope = RuntimeStartupLogStore.Scope.LOCAL_TUN,
            transportFactory = { VpnTunTransport(this) },
            specFactory = { ctx -> SessionRuntimeSpecFactory(ctx).createTunSpec() },
            logTag = "LOCAL_TUN",
        )
    }

    override fun onCreate() {
        super.onCreate()
        Global.init(appContextOrSelf)
        controller.onCreate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        controller.onStartCommand(startId)
        return START_STICKY
    }

    override fun onDestroy() {
        controller.onDestroy()
        super.onDestroy()
        cancelAndJoinBlocking()
    }

    override fun onRevoke() {
        controller.onVpnRevoked()
        super.onRevoke()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        controller.onTrimMemory()
    }
}
