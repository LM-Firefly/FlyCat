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
 * Copyright (c)  YumeLira 2025 - Present
 *
 */

import java.io.File
import kotlin.system.exitProcess

// Thin entry point kept for existing docs/CI invocations. The actual native build
// pipeline lives in scripts/native-build.py (python3 scripts/native-build.py --help).
// Delegating here keeps both entry points identical.
val script = File("scripts/native-build.py")
if (!script.isFile) {
    System.err.println("scripts/native-build.py not found; run this script from the repository root")
    exitProcess(2)
}
val isWindows = System.getProperty("os.name").lowercase().contains("win")
val candidates = if (isWindows) listOf("py", "python", "python3") else listOf("python3", "python")
var exitCode = 127
var launched = false
for (candidate in candidates) {
    try {
        val command = if (candidate == "py") {
            listOf("py", "-3", script.absolutePath, *args)
        } else {
            listOf(candidate, script.absolutePath, *args)
        }
        val process = ProcessBuilder(command).inheritIO().start()
        exitCode = process.waitFor()
        launched = true
        break
    } catch (_: Exception) {
        continue
    }
}
if (!launched) {
    System.err.println("No Python 3 interpreter found to run scripts/native-build.py")
}
exitProcess(exitCode)
