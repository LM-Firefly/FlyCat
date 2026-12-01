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

plugins {
    id("flycat-compose-library")
    kotlin("plugin.serialization")
}

android {
    namespace = "com.github.lmfirefly.flycat.ui"
}

dependencies {
    implementation(project(":core"))
    implementation(project(":locale"))
    implementation(libs.timber)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.decompose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.sketch.compose)
    implementation(libs.sketch.http)
    implementation(libs.sketch.svg)
    implementation(libs.sketch.animated.gif)
    implementation(libs.sketch.animated.webp)
    implementation(libs.sketch.compose.resources)
    implementation(libs.shapes)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.preference)
    // 玻璃组件公开 API 暴露 LayerBackdrop/Backdrop/GlassMaterial 等类型，需 api 传递给消费方。
    api(libs.miuix.blur.android)
    api(libs.miuix.material)
    api(libs.miuix.glass)
    api(libs.miuix.icons.symbol)
    implementation(libs.androidx.navigationevent.compose)
}
