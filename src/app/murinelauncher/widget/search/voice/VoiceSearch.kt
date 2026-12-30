package app.murinelauncher.widget.search.voice

import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.util.Log
import android.widget.Toast
import app.murinelauncher.widget.search.MurineSearchBoxView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherConstants.ActivityCodes.REQUEST_SYSTEM_VOICE_SEARCH
import com.android.launcher3.R

object VoiceSearch {
    private const val TAG = "MurineVoiceSearch"

    @JvmStatic
    fun onMicTapped(launcher: Launcher) {
        startSystemRecognizer(launcher)
    }

    private fun startSystemRecognizer(launcher: Launcher) {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PROMPT, launcher.getString(R.string.murine_voice_search_prompt))
            }
            launcher.startActivityForResult(intent, REQUEST_SYSTEM_VOICE_SEARCH)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No speech recognizer found", e)
            Toast.makeText(launcher, R.string.voice_search_no_system_recognizer, Toast.LENGTH_SHORT).show()
        }
    }

    @JvmStatic
    fun onSystemRecognizerResult(launcher: Launcher, data: Intent?) {
        val query = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!query.isNullOrBlank()) MurineSearchBoxView.showWithQuery(launcher, query)
    }
}
