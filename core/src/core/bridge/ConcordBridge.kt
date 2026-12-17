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

package com.github.lmfirefly.flycat.core.bridge

import androidx.annotation.Keep

/**
 * Thin JNI host for a side-loaded Concord kernel (`libconcord.so`).
 *
 * The native side owns the Concord session and forwards every JSON-RPC message to
 * [ConcordMessageInterface]; the protocol itself is spoken in Kotlin.
 */
@Keep
object ConcordBridge {
    /** Whether the given kernel library is already mapped in this process. */
    external fun nativeAvailable(libraryPath: String): Boolean

    /** Starts the core (once per process) and opens one message session. */
    external fun nativeStart(libraryPath: String, callback: ConcordMessageInterface): Boolean

    /** Sends one JSON-RPC message on the session. */
    external fun nativeSend(message: String): Boolean

    /** Hands the VpnService descriptor to the core; returns the `inherited` handle. */
    external fun nativeAdoptFd(fd: Int): Long

    /** Registers the socket-protect and owner-lookup callbacks the core asks for. */
    external fun nativeSetPlatformHost(tun: TunInterface): Boolean

    /** Clears the platform callbacks before the VPN is torn down. */
    external fun nativeClearPlatformHost()

    /** Closes the session (the core itself lives for the process lifetime). */
    external fun nativeStop()
}

@Keep
interface ConcordMessageInterface {
    fun received(payload: String)
}
