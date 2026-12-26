package app.openlisten.core

/** The captions' speech model: Kroko's English community model, CC BY-SA. See the README. */
object SpeechModel {
    const val NAME = "kroko-en-2025-08-06"

    private const val BASE_URL =
        "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06" +
            "/resolve/572aaf4e2e0c603c3fc2a574d096e755a178faa1/"

    val FILES = listOf(
        file(
            "encoder.onnx", 70_092_599,
            "d4881c57449d581e0770fd53fa66c2fdc6cd167d92ece7c715e603defc96d9d4",
        ),
        file(
            "decoder.onnx", 617_488,
            "455ba38466fce8d5a57e7db68a323b684079ca4d9e1dd93a740d9b2429aae3b1",
        ),
        file(
            "joiner.onnx", 336_817,
            "d406f616736350e2a7df3e39398b78eb2fc1a2ca6973a19d3853fa3227e25b52",
        ),
        file(
            "tokens.txt", 6_310,
            "396dbeb5f4858875690716084f54e90d339679d0ba3e6b5b584f3d7589254d2d",
        ),
    )

    private fun file(name: String, size: Long, sha256: String) =
        RemoteFile(name, BASE_URL + name, size, sha256)
}
