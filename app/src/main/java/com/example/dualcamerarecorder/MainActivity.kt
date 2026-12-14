package com.example.dualcamerarecorder

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ConcurrentCamera
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import com.example.dualcamerarecorder.databinding.ActivityMainBinding
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var backVideoCapture: VideoCapture<Recorder>? = null
    private var frontVideoCapture: VideoCapture<Recorder>? = null
    private var backRecording: Recording? = null
    private var frontRecording: Recording? = null
    private var isRecording = false

    private val timerHandler = Handler(Looper.getMainLooper())
    private var recordingStartMs = 0L

    private val timerRunnable = object : Runnable {
        override fun run() {
            val elapsed = System.currentTimeMillis() - recordingStartMs
            val mins = TimeUnit.MILLISECONDS.toMinutes(elapsed)
            val secs = TimeUnit.MILLISECONDS.toSeconds(elapsed) % 60
            binding.timerText.text = String.format(Locale.US, "%02d:%02d", mins, secs)
            timerHandler.postDelayed(this, 500)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.values.all { it }
        if (allGranted) {
            startDualCamera()
        } else {
            binding.statusText.text = "Camera & Audio permissions are required."
            binding.recordButton.isEnabled = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.recordButton.setOnClickListener {
            if (isRecording) stopDualRecording() else startDualRecording()
        }

        if (hasAllPermissions()) {
            startDualCamera()
        } else {
            permissionLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            )
        }
    }

    private fun hasAllPermissions(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun startDualCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            var backSelector: CameraSelector? = null
            var frontSelector: CameraSelector? = null

            for (cameraInfoList in cameraProvider.availableConcurrentCameraInfos) {
                val hasBack = cameraInfoList.find { it.lensFacing == CameraSelector.LENS_FACING_BACK }
                val hasFront = cameraInfoList.find { it.lensFacing == CameraSelector.LENS_FACING_FRONT }
                if (hasBack != null && hasFront != null) {
                    backSelector = hasBack.cameraSelector
                    frontSelector = hasFront.cameraSelector
                    break
                }
            }

            if (backSelector == null || frontSelector == null) {
                binding.statusText.text = "This device hardware does not support simultaneous Front + Back cameras."
                binding.recordButton.isEnabled = false
                return@addListener
            }

            try {
                cameraProvider.unbindAll()

                val backPreview = Preview.Builder().build().apply {
                    setSurfaceProvider(binding.backPreviewView.surfaceProvider)
                }
                val frontPreview = Preview.Builder().build().apply {
                    setSurfaceProvider(binding.frontPreviewView.surfaceProvider)
                }

                val backRecorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HD))
                    .build()
                val frontRecorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HD))
                    .build()

                backVideoCapture = VideoCapture.withOutput(backRecorder)
                frontVideoCapture = VideoCapture.withOutput(frontRecorder)

                val backUseCaseGroup = UseCaseGroup.Builder()
                    .addUseCase(backPreview)
                    .addUseCase(backVideoCapture!!)
                    .build()

                val frontUseCaseGroup = UseCaseGroup.Builder()
                    .addUseCase(frontPreview)
                    .addUseCase(frontVideoCapture!!)
                    .build()

                val backConfig = ConcurrentCamera.SingleCameraConfig(
                    backSelector, backUseCaseGroup, this
                )
                val frontConfig = ConcurrentCamera.SingleCameraConfig(
                    frontSelector, frontUseCaseGroup, this
                )

                cameraProvider.bindToLifecycle(listOf(backConfig, frontConfig))
                binding.statusText.text = "Dual Camera Ready (Front + Back)"
            } catch (e: Exception) {
                binding.statusText.text = "Failed to start dual camera: ${e.localizedMessage}"
                binding.recordButton.isEnabled = false
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startDualRecording() {
        val backCap = backVideoCapture ?: return
        val frontCap = frontVideoCapture ?: return

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())

        backRecording = startSingleRecording(backCap, "DualCam_BACK_$timestamp", withAudio = true)
        frontRecording = startSingleRecording(frontCap, "DualCam_FRONT_$timestamp", withAudio = false)

        isRecording = true
        binding.recordButton.text = "STOP"
        binding.statusText.text = "Recording both cameras to Movies/DualCameraRecorder..."
        recordingStartMs = System.currentTimeMillis()
        binding.timerText.visibility = View.VISIBLE
        timerHandler.post(timerRunnable)
    }

    private fun startSingleRecording(
        videoCapture: VideoCapture<Recorder>,
        fileName: String,
        withAudio: Boolean
    ): Recording {
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/DualCameraRecorder")
        }

        val outputOptions = MediaStoreOutputOptions.Builder(
            contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(contentValues).build()

        var pending = videoCapture.output.prepareRecording(this, outputOptions)
        if (withAudio && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            pending = pending.withAudioEnabled()
        }

        return pending.start(ContextCompat.getMainExecutor(this)) { event ->
            if (event is VideoRecordEvent.Finalize) {
                if (!event.hasError()) {
                    Toast.makeText(this, "Saved: $fileName.mp4", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Error saving $fileName", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun stopDualRecording() {
        backRecording?.stop()
        frontRecording?.stop()
        backRecording = null
        frontRecording = null
        isRecording = false

        timerHandler.removeCallbacks(timerRunnable)
        binding.timerText.visibility = View.GONE
        binding.recordButton.text = "REC"
        binding.statusText.text = "Saved to Movies/DualCameraRecorder"
    }

    override fun onDestroy() {
        super.onDestroy()
        timerHandler.removeCallbacks(timerRunnable)
    }
}
