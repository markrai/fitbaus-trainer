// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

internal class ManualHoldWrite(
    val level: Int,
    val origin: String,
    val mayTransmit: () -> Boolean,
    val complete: (Boolean) -> Unit,
)
