package com.example.test1

import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ChatActivity : AppCompatActivity() {

    private var engine: Engine? = null
    private var conversation: Conversation? = null

    private lateinit var chatText: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var sendBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()

        val modelFile = File(getExternalFilesDir(null), "model.litertlm")
        if (!modelFile.exists()) {
            chatText.text = "Model not found.\n\nCopy model.litertlm to:\n${modelFile.path}"
            return
        }

        val score = intent.getIntExtra("score", -1)
        val hazardInfo = if (score >= 0) {
            "The driver's app just detected a possible pothole with $score% confidence " +
                    "(lat ${intent.getDoubleExtra("lat", 0.0)}, " +
                    "lng ${intent.getDoubleExtra("lng", 0.0)})."
        } else {
            "No hazard has been detected yet in this session."
        }
        val systemPrompt = """
            You are a road safety assistant inside a pothole detection app used in India.
            $hazardInfo
            Give short, practical advice (2 to 4 sentences): check tyres and steering after
            hitting a pothole, slow down, take a photo if it is safe, and use a different
            route if the road is badly damaged.
            Never invent phone numbers, email addresses, laws, fines or complaint procedures.
            To report a pothole, tell the user to press the Report button in the app.
            If you are not sure about something, say so.
        """.trimIndent()

        chatText.text = "Loading assistant (this can take a while)..."
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.Default) {
                try {
                    val e = Engine(
                        EngineConfig(
                            modelPath = modelFile.path,
                            backend = Backend.CPU(),
                            cacheDir = cacheDir.path
                        )
                    )
                    e.initialize()
                    engine = e
                    conversation = e.createConversation(
                        ConversationConfig(systemInstruction = Contents.of(systemPrompt))
                    )
                    true
                } catch (t: Throwable) {
                    Log.e(TAG, "Engine init failed", t)
                    false
                }
            }
            if (ok) {
                chatText.text = "Ask about the last hazard, or what to do next."
                sendBtn.isEnabled = true
            } else {
                chatText.text = "Could not load the model. Check Logcat for 'ChatActivity'."
            }
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            fitsSystemWindows = true
        }
        scroll = ScrollView(this)
        chatText = TextView(this).apply { textSize = 16f }
        scroll.addView(chatText)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        input = EditText(this).apply { hint = "Type your question" }
        sendBtn = Button(this).apply {
            text = "Send"
            isEnabled = false
            setOnClickListener { send() }
        }
        root.addView(input, LinearLayout.LayoutParams(-1, -2))
        root.addView(sendBtn, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
    }

    private fun send() {
        val question = input.text.toString().trim()
        val conv = conversation ?: return
        if (question.isEmpty()) return
        input.setText("")
        sendBtn.isEnabled = false
        chatText.append("\n\nYou: $question\n\nAssistant: ")

        lifecycleScope.launch {
            conv.sendMessageAsync(question)
                .catch { chatText.append("\n[Error: ${it.message}]") }
                .collect {
                    chatText.append(it.toString())
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            sendBtn.isEnabled = true
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        conversation?.close()
        engine?.close()
    }

    companion object {
        private const val TAG = "ChatActivity"
    }
}