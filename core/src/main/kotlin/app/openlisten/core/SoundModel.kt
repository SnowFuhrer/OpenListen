package app.openlisten.core

/**
 * The model that tells singing from talking: CED-tiny, Apache-2.0. See the README.
 * It scores how likely each of AudioSet's 527 sounds is in a few seconds of audio.
 */
object SoundModel {
    const val NAME = "ced-tiny-2024-04-19"
    const val MODEL = "model.int8.onnx"
    const val LABELS = "class_labels_indices.csv"

    private const val BASE_URL =
        "https://huggingface.co/k2-fsa/sherpa-onnx-ced-tiny-audio-tagging-2024-04-19" +
            "/resolve/efe3a5cfad74e56598d855d055006903adc00e38/"

    val FILES = listOf(
        file(MODEL, 6_133_417, "73aa22e783115f6a4ae169b36089907e07d0fd44795595eddea9c1bfc74cc945"),
        file(LABELS, 14_675, "cdd1049833c4b86127c2773ac0d14a2754b6a6d0d1798002ed5c66e699708429"),
    )

    /** How many sounds to ask the model for. Fewer could leave out one that matters here. */
    const val SOUNDS = 527

    private val TALKING = setOf(0, 1, 2, 3, 4, 5)
    private val SINGING = setOf(27, 28, 30, 31, 32, 33, 34, 254, 259)
    private val MUSIC = 137..282

    /** Adds up one answer from the model, given one sound at a time. */
    class Scores {
        var talking = 0f
            private set
        var singing = 0f
            private set
        var music = 0f
            private set

        fun add(sound: Int, score: Float) {
            if (sound in TALKING) talking = maxOf(talking, score)
            if (sound in SINGING) singing = maxOf(singing, score)
            if (sound in MUSIC) music = maxOf(music, score)
        }
    }

    private fun file(name: String, size: Long, sha256: String) =
        RemoteFile(name, BASE_URL + name, size, sha256)
}
