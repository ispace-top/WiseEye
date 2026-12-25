package top.ispace.wiseeye

import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import top.ispace.wiseeye.data.ConfigStore
import top.ispace.wiseeye.util.UiUtil
import com.google.android.material.button.MaterialButton

class ConfigActivity : AppCompatActivity() {

    private val resolutions = listOf(
        "640x480" to (640 to 480),
        "1280x720" to (1280 to 720),
        "1920x1080" to (1920 to 1080)
    )
    private val fpsList = listOf(15, 20, 25, 30)

    private lateinit var spResolution: Spinner
    private lateinit var spFps: Spinner
    private lateinit var etBitrate: EditText
    private lateinit var etUsername: EditText
    private lateinit var etPassword: EditText
    private lateinit var etRtmp: EditText
    private lateinit var etPort: EditText
    private lateinit var cbAutoStart: CheckBox

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiUtil.enableImmersive(this)
        UiUtil.applyOrientation(this)
        setContentView(R.layout.activity_config)

        spResolution = findViewById(R.id.spResolution)
        spFps = findViewById(R.id.spFps)
        etBitrate = findViewById(R.id.etBitrate)
        etUsername = findViewById(R.id.etUsername)
        etPassword = findViewById(R.id.etPassword)
        etRtmp = findViewById(R.id.etRtmp)
        etPort = findViewById(R.id.etPort)
        cbAutoStart = findViewById(R.id.cbAutoStart)
        cbAutoStart.isChecked = ConfigStore.isAutoStart(this)

        // 分辨率
        spResolution.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, resolutions.map { it.first }
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        val curW = ConfigStore.width(this)
        val curH = ConfigStore.height(this)
        spResolution.setSelection(resolutions.indexOfFirst { it.second.first == curW && it.second.second == curH }.coerceAtLeast(0))

        // 帧率
        spFps.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, fpsList.map { it.toString() })
            .apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        spFps.setSelection(fpsList.indexOf(ConfigStore.fps(this)).coerceAtLeast(0))

        // 当前值
        etBitrate.setText(ConfigStore.bitrate(this).toString())
        etUsername.setText(ConfigStore.username(this))
        etPassword.setText(ConfigStore.password(this))
        etRtmp.setText(ConfigStore.rtmpUrl(this))
        etPort.setText(ConfigStore.rtspPort(this).toString())

        findViewById<MaterialButton>(R.id.btnSave).setOnClickListener {
            val bitrate = etBitrate.text.toString().trim().toIntOrNull()
            if (bitrate == null || bitrate !in 200_000..10_000_000) {
                Toast.makeText(this, "码率请输入 200000～10000000 之间的整数", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val port = etPort.text.toString().trim().toIntOrNull()
            if (port == null || port !in 1024..65535) {
                Toast.makeText(this, "RTSP 端口请输入 1024～65535 之间的整数", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val username = etUsername.text.toString().trim()
            if (username.isEmpty()) {
                Toast.makeText(this, "RTSP 用户名不能为空", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val (w, h) = resolutions[spResolution.selectedItemPosition].second
            ConfigStore.setResolution(this, w, h)
            ConfigStore.setFps(this, fpsList[spFps.selectedItemPosition])
            ConfigStore.setBitrate(this, bitrate)
            ConfigStore.setRtspPort(this, port)
            ConfigStore.setCredentials(this, username, etPassword.text.toString())
            ConfigStore.setRtmpUrl(this, etRtmp.text.toString().trim())
            ConfigStore.setAutoStart(this, cbAutoStart.isChecked)
            Toast.makeText(this, "已保存，重新开播后生效", Toast.LENGTH_SHORT).show()
            finish()
        }

        findViewById<MaterialButton>(R.id.btnAbout).setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }
    }
}
