package io.github.weicheng14159.einknfc.epd

/**
 * Waveshare passive-NFC e-paper panels that use the standard NfcA (0xCD) protocol.
 *
 * Values come from the Waveshare SDK tables as documented by magic-epaper-app
 * (Apache-2.0) and cross-checked against the Flipper Zero nfc_eink app.
 *
 * @param typeCode    panel id sent with the "select type" command (0xCD 0x00).
 * @param chunkSize   image bytes per data packet (0xCD 0x08 <len> <data...>).
 * @param chunkCount  number of data packets; chunkSize * chunkCount == width * height / 8.
 */
enum class DisplayModel(
    val label: String,
    val width: Int,
    val height: Int,
    val typeCode: Int,
    val chunkSize: Int,
    val chunkCount: Int,
    /** Some panels need an explicit 0xCD 0x08 trailer packet before "refresh". */
    val sendsTrailer: Boolean = false,
) {
    EPD_7IN5("Waveshare 7.5\" (800×480)", 800, 480, typeCode = 14, chunkSize = 120, chunkCount = 400),
    EPD_7IN5_HD("Waveshare 7.5\" HD (880×528)", 880, 528, typeCode = 17, chunkSize = 120, chunkCount = 484, sendsTrailer = true),
    EPD_4IN2("Waveshare 4.2\" (400×300)", 400, 300, typeCode = 10, chunkSize = 100, chunkCount = 150);

    val frameBytes: Int get() = width * height / 8

    init {
        require(chunkSize * chunkCount == frameBytes) { "$name: chunk table does not match resolution" }
    }
}
