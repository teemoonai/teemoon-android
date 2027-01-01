// ports: teemoon/Providers/Provider+Presets.swift (iOS v1.3.2; KnownModel.fireworksPrices; rune dropped after d78ce9d0, re-read against
//        docs.fireworks.ai/serverless/pricing on 2027-01-01)
package ai.teemoon.providers

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Both apps quote identical Fireworks prices. This is iOS's table at
 * 7cbc3b7c, row for row: a price change lands on iOS first and is copied here with its sha, and this test fails until the
 * Android table matches. tools/fireworks_price_parity.py checks the same against a local teemoon-ios checkout.
 */
class FireworksPriceParityTest {
    private val ios = mapOf(
        "accounts/fireworks/models/kimi-k3" to "$3.00/$15.00",
        "accounts/fireworks/models/ember-1" to "$3.00/$15.00",
        "accounts/fireworks/models/deepseek-v4p1-flash" to "$0.30/$1.20",
        "accounts/fireworks/models/deepseek-v4p1-flash-1017" to "$0.30/$1.20",
        "accounts/fireworks/models/deepseek-v4p1-flash-1214" to "$0.15/$0.60",
        "accounts/fireworks/models/muse-spark-open" to "$1.25/$4.25",
        "accounts/fireworks/models/glm-5p3" to "$1.40/$4.40",
        "accounts/fireworks/models/glm-5p3-flash" to "$0.15/$0.50",
        "accounts/fireworks/models/qwen3p8-max" to "$2.00/$6.00",
        "accounts/fireworks/models/minimax-m3" to "$0.30/$1.20",
        "accounts/fireworks/models/minimax-m3p1-flash" to "$0.15/$0.60",
        "accounts/fireworks/models/kimi-k3p1-pro" to "$2.00/$10.00",
        "accounts/fireworks/models/qwen4-max" to "$1.50/$4.50",
        "accounts/fireworks/models/inkling-2-small" to "$0.30/$1.00",
        "accounts/fireworks/models/inkling-2-mini" to "$0.15/$0.50",
        "accounts/fireworks/models/hy4-flash" to "$0.07/$0.281",
        "accounts/fireworks/models/hy4p1-flash" to "$0.07/$0.281",
        "accounts/fireworks/models/glm-5p4" to "$1.40/$4.40",
        "accounts/fireworks/models/kimi-k3p2-flash" to "$0.30/$1.20",
        "accounts/fireworks/models/minimax-m4" to "$0.80/$3.10",
        "accounts/fireworks/models/nemotron-3p5-super-vl" to "$0.20/$0.50",
    )

    @Test fun theTableIsIosRowForRow() {
        assertEquals(ios.toSortedMap(), FireworksAdapter.fireworksPrices.toSortedMap())
    }
}
