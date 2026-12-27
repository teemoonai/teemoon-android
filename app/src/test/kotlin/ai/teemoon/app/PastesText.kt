// A paste as text, as the page's own reader hands it over (KeyPasteCard parses it once, for the rows and the drawing).
package ai.teemoon.app

import ai.teemoon.providers.AddKeysModel
import ai.teemoon.providers.KeyPaste

internal fun AddKeysModel.paste(text: String) = apply(KeyPaste.parse(text))
