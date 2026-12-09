package io.ericlee.niconeko.data

import io.ericlee.niconeko.BuildConfig

internal object ClientIdentity {
    const val NAME = "Niconeko"
    const val USER_AGENT = "Niconeko/${BuildConfig.VERSION_NAME} (Android)"
}
