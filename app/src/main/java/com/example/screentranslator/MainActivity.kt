package com.example.screentranslator

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class MainActivity : AppCompatActivity() {

    private lateinit var apiKey: EditText
    private lateinit var targetLang: EditText
    private lateinit var modeGroup: RadioGroup
    private lateinit var modelGroup: RadioGroup
    private lateinit var startButton: Button

    private val captureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            val i = Intent(this, TranslatorService::class.java)
                .putExtra(TranslatorService.EXTRA_RESULT_CODE, res.resultCode)
                .putExtra(TranslatorService.EXTRA_DATA, res.data)
            ContextCompat.startForegroundService(this, i)
            Toast.makeText(this, "번역 버튼이 켜졌어요. 보던 앱으로 이동하세요.", Toast.LENGTH_LONG).show()
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "화면 캡처 권한이 필요해요", Toast.LENGTH_SHORT).show()
        }
        refreshButton()
    }

    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        requestCapture()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Android 15+는 화면이 상단바·하단바 아래까지 그려지므로 그만큼 여백을 줌
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        apiKey = findViewById(R.id.apiKey)
        targetLang = findViewById(R.id.targetLang)
        modeGroup = findViewById(R.id.modeGroup)
        modelGroup = findViewById(R.id.modelGroup)
        startButton = findViewById(R.id.startButton)

        apiKey.setText(Prefs.apiKey(this))
        targetLang.setText(Prefs.targetLang(this))
        modeGroup.check(if (Prefs.mode(this) == Prefs.MODE_NOVEL) R.id.modeNovel else R.id.modeManga)
        modelGroup.check(if (Prefs.model(this) == Prefs.MODEL_QUALITY) R.id.modelSonnet else R.id.modelHaiku)

        // 실행 중에도 모드/모델 변경이 바로 반영되도록 즉시 저장
        modeGroup.setOnCheckedChangeListener { _, _ -> save() }
        modelGroup.setOnCheckedChangeListener { _, _ -> save() }

        startButton.setOnClickListener {
            if (TranslatorService.running) {
                startService(Intent(this, TranslatorService::class.java).setAction(TranslatorService.ACTION_STOP))
                startButton.postDelayed({ refreshButton() }, 300)
            } else {
                start()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshButton()
    }

    override fun onPause() {
        super.onPause()
        save()
    }

    private fun refreshButton() {
        startButton.text = if (TranslatorService.running) "번역 중지" else "번역 시작"
    }

    private fun save() {
        Prefs.save(
            this,
            apiKey.text.toString().trim(),
            targetLang.text.toString().trim().ifEmpty { "한국어" },
            if (modeGroup.checkedRadioButtonId == R.id.modeNovel) Prefs.MODE_NOVEL else Prefs.MODE_MANGA,
            if (modelGroup.checkedRadioButtonId == R.id.modelSonnet) Prefs.MODEL_QUALITY else Prefs.MODEL_FAST,
        )
    }

    private fun start() {
        save()
        if (Prefs.apiKey(this).isBlank()) {
            Toast.makeText(this, "API 키를 입력하세요", Toast.LENGTH_SHORT).show(); return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "'다른 앱 위에 표시'를 허용한 뒤 다시 눌러주세요", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        requestCapture()
    }

    private fun requestCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            // 좌표가 맞도록 '전체 화면' 공유로 고정
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        captureLauncher.launch(intent)
    }
}
