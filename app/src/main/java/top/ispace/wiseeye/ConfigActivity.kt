package top.ispace.wiseeye

import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.EditText
import android.view.View
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import top.ispace.wiseeye.data.ConfigStore
import top.ispace.wiseeye.keepalive.ScreenOffHelper
import top.ispace.wiseeye.util.UiUtil
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup

class ConfigActivity : AppCompatActivity() {

    private val resolutions = listOf(
        "640x480" to (640 to 480),
        "1280x720" to (1280 to 720),
        "1920x1080" to (1920 to 1080)
    )
    private val fpsList = listOf(15, 20, 25, 30)
    private val orientationOptions = listOf("横屏", "竖屏")
    private val retentionDayOptions = listOf(1, 3, 7, 14, 30)
    private val storageGbOptions = listOf(1, 2, 4, 8, 16, 32)

    private lateinit var spResolution: Spinner
    private lateinit var spFps: Spinner
    private lateinit var spOrientation: Spinner
    private lateinit var etBitrate: EditText
    private lateinit var etUsername: EditText
    private lateinit var etPassword: EditText
    private lateinit var etRtmp: EditText
    private lateinit var etPort: EditText
    private lateinit var cbAutoStart: SwitchCompat
    private lateinit var cbKeepScreenOn: SwitchCompat
    private lateinit var cbSubStream: SwitchCompat
    private lateinit var cbLocalRecording: SwitchCompat
    private lateinit var spRetentionDays: Spinner
    private lateinit var spMaxStorage: Spinner
    private lateinit var tgPushMode: MaterialButtonToggleGroup

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiUtil.applyOrientation(this)
        setContentView(R.layout.activity_config)
        UiUtil.applyLightSystemBars(this)
        UiUtil.applyContentInsets(findViewById(R.id.root))

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        spResolution = findViewById(R.id.spResolution)
        spFps = findViewById(R.id.spFps)
        etBitrate = findViewById(R.id.etBitrate)
        etUsername = findViewById(R.id.etUsername)
        etPassword = findViewById(R.id.etPassword)
        etRtmp = findViewById(R.id.etRtmp)
        etPort = findViewById(R.id.etPort)
        cbAutoStart = findViewById(R.id.cbAutoStart)
        cbAutoStart.isChecked = ConfigStore.isAutoStart(this)
        cbKeepScreenOn = findViewById(R.id.cbKeepScreenOn)
        cbKeepScreenOn.isChecked = ConfigStore.keepScreenOn(this)
        cbSubStream = findViewById(R.id.cbSubStream)
        cbSubStream.isChecked = ConfigStore.subStreamEnabled(this)
        cbLocalRecording = findViewById(R.id.cbLocalRecording)
        cbLocalRecording.isChecked = ConfigStore.recordingEnabled(this)
        spRetentionDays = findViewById(R.id.spRetentionDays)
        spRetentionDays.adapter = ArrayAdapter(
            this, R.layout.item_spinner_value, retentionDayOptions.map { "$it 天" }
        ).apply { setDropDownViewResource(R.layout.item_spinner_dropdown) }
        val savedDays = ConfigStore.recordingMaxDays(this)
        spRetentionDays.setSelection(
            retentionDayOptions.indexOf(savedDays).takeIf { it >= 0 }
                ?: retentionDayOptions.indices.minByOrNull { kotlin.math.abs(retentionDayOptions[it] - savedDays) }
                ?: 0
        )
        spMaxStorage = findViewById(R.id.spMaxStorage)
        spMaxStorage.adapter = ArrayAdapter(
            this, R.layout.item_spinner_value, storageGbOptions.map { "$it GB" }
        ).apply { setDropDownViewResource(R.layout.item_spinner_dropdown) }
        val savedMb = ConfigStore.recordingMaxMb(this)
        spMaxStorage.setSelection(
            storageGbOptions.indexOfFirst { it * 1024 == savedMb }.takeIf { it >= 0 }
                ?: storageGbOptions.indices.minByOrNull { kotlin.math.abs(storageGbOptions[it] * 1024 - savedMb) }
                ?: 2
        )

        fun updateRecordingPolicyEnabled() {
            val enabled = cbLocalRecording.isChecked
            spRetentionDays.isEnabled = enabled
            spMaxStorage.isEnabled = enabled
            spRetentionDays.alpha = if (enabled) 1f else 0.4f
            spMaxStorage.alpha = if (enabled) 1f else 0.4f
        }
        cbLocalRecording.setOnCheckedChangeListener { _, _ -> updateRecordingPolicyEnabled() }
        updateRecordingPolicyEnabled()

        findViewById<View>(R.id.btnResourceWarning).setOnClickListener { showResourceWarning() }
        tgPushMode = findViewById(R.id.tgPushMode)
        tgPushMode.check(
            when (ConfigStore.pushMode(this)) {
                ConfigStore.MODE_RTMP -> R.id.btnModeRtmp
                ConfigStore.MODE_BOTH -> R.id.btnModeBoth
                else -> R.id.btnModeRtsp
            }
        )

        // 分辨率
        spResolution.adapter = ArrayAdapter(
            this, R.layout.item_spinner_value, resolutions.map { it.first }
        ).apply { setDropDownViewResource(R.layout.item_spinner_dropdown) }
        val curW = ConfigStore.width(this)
        val curH = ConfigStore.height(this)
        spResolution.setSelection(resolutions.indexOfFirst { it.second.first == curW && it.second.second == curH }.coerceAtLeast(0))

        // 帧率
        spFps.adapter = ArrayAdapter(this, R.layout.item_spinner_value, fpsList.map { it.toString() })
            .apply { setDropDownViewResource(R.layout.item_spinner_dropdown) }
        spFps.setSelection(fpsList.indexOf(ConfigStore.fps(this)).coerceAtLeast(0))

        // 输出方向：0=横屏，90=竖屏。保存后由主页自动切换布局并重启推流。
        spOrientation = findViewById(R.id.spOrientation)
        spOrientation.adapter = ArrayAdapter(
            this, R.layout.item_spinner_value, orientationOptions
        ).apply { setDropDownViewResource(R.layout.item_spinner_dropdown) }
        spOrientation.setSelection(if (ConfigStore.rotation(this) == 90) 1 else 0)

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
            val mode = when (tgPushMode.checkedButtonId) {
                R.id.btnModeRtmp -> ConfigStore.MODE_RTMP
                R.id.btnModeBoth -> ConfigStore.MODE_BOTH
                else -> ConfigStore.MODE_RTSP
            }
            val rtmp = etRtmp.text.toString().trim()
            if (ConfigStore.usesRtmp(mode) && rtmp.isEmpty()) {
                Toast.makeText(this, "请先填写 RTMP 推流地址，或将推流方式改为仅 RTSP", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (rtmp.isNotEmpty() && top.ispace.wiseeye.rtmp.parseRtmpUrl(rtmp) == null) {
                Toast.makeText(this, "RTMP 地址格式无效。示例：rtmp://192.168.1.10:1935/live/stream 或 rtmps://...", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val (w, h) = resolutions[spResolution.selectedItemPosition].second
            ConfigStore.setResolution(this, w, h)
            ConfigStore.setFps(this, fpsList[spFps.selectedItemPosition])
            ConfigStore.setBitrate(this, bitrate)
            ConfigStore.setRotation(this, if (spOrientation.selectedItemPosition == 1) 90 else 0)
            ConfigStore.setRtspPort(this, port)
            ConfigStore.setCredentials(this, username, etPassword.text.toString())
            ConfigStore.setRtmpUrl(this, rtmp)
            ConfigStore.setPushMode(this, mode)
            ConfigStore.setAutoStart(this, cbAutoStart.isChecked)
            ConfigStore.setKeepScreenOn(this, cbKeepScreenOn.isChecked)
            ConfigStore.setSubStreamEnabled(this, cbSubStream.isChecked)
            ConfigStore.setRecordingEnabled(this, cbLocalRecording.isChecked)
            ConfigStore.setRecordingMaxDays(this, retentionDayOptions[spRetentionDays.selectedItemPosition])
            ConfigStore.setRecordingMaxMb(this, storageGbOptions[spMaxStorage.selectedItemPosition] * 1024)
            Toast.makeText(this, "已保存，重新开播后生效", Toast.LENGTH_SHORT).show()
            finish()
        }

        findViewById<View>(R.id.btnAbout).setOnClickListener {
            UiUtil.openAbout(this)
        }
        findViewById<View>(R.id.btnScreenOff).setOnClickListener {
            ScreenOffHelper.lockIfStreaming(this)
        }
    }

    private fun showResourceWarning() {
        AlertDialog.Builder(this)
            .setTitle("资源占用与安全提示")
            .setMessage(
                "长时间推流与本地录像会持续占用硬件资源，开启前请了解以下风险：\n\n" +
                    "• 耗电与发热：双码流会同时渲染、编码两路视频，CPU/GPU 占用、耗电和发热都会增加。请保持稳定供电并通风散热，避免放在被褥、密闭盒子或阳光直射处。\n\n" +
                    "• 电池老化：7×24 小时插电运行会加速电池老化，长期高温有鼓包风险。建议定期检查电池与温度，发现异常立即停用。\n\n" +
                    "• Flash 寿命：本地循环录像会持续写入手机闪存，产生大量写入并占用存储，长期运行会加速闪存磨损。建议按需开启录像，并合理设置保留天数与存储上限；被删除的录像不可恢复。\n\n" +
                    "• 运行环境：请确保手机散热良好、使用可靠电源。不建议将本应用作为唯一的重要安防存储，关键录像请做好备份。\n\n" +
                    "• 设置生效：子码流与录像开关修改后需重新开播生效；录像保存在应用专属目录，卸载应用会清空。"
            )
            .setPositiveButton("我知道了", null)
            .show()
    }
}
