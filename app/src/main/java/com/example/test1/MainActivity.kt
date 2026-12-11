package com.example.test1

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private data class HazardRecord(
        val timeMs: Long, val score: Float, val lat: Double, val lng: Double
    )

    private lateinit var cameraExecutor: ExecutorService
    private lateinit var viewFinder: PreviewView
    private lateinit var overlay: OverlayView
    private lateinit var statusText: TextView
    private lateinit var lastHazardText: TextView
    private lateinit var btnTorch: Button
    private lateinit var btnNight: Button
    private lateinit var fusedClient: FusedLocationProviderClient
    private lateinit var haptics: Haptics

    private var camera: Camera? = null
    private var torchOn = false
    private var lastBoostShown = false

    @Volatile private var requireMoving = DEFAULT_REQUIRE_MOVING
    @Volatile private var lastLocation: Location? = null
    @Volatile private var lastHazard: HazardRecord? = null
    private var lastLoggedLocation: Location? = null
    private var lastLogTime = 0L
    private var lastAlertTime = 0L
    private var hazardCount = 0
    private var consecutiveHits = 0

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            lastLocation = result.lastLocation
        }
    }

    private val hazardDetector: RoadHazardDetector by lazy {
        RoadHazardDetector(this).also { det ->
            det.onResult = { list, w, h ->
                overlay.setResults(list, w, h)
                handleDetections(list)
                if (det.boostActive != lastBoostShown) {
                    lastBoostShown = det.boostActive
                    runOnUiThread { updateNightLabel() }
                }
            }
        }
    }

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startCamera()
                requestLocationIfNeeded()
            } else {
                Toast.makeText(
                    this, "Camera permission is required to detect road hazards.",
                    Toast.LENGTH_LONG
                ).show()
                finish()
            }
        }

    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startLocationUpdates()
            } else {
                Toast.makeText(
                    this, "Location denied: hazards won't be tagged with GPS.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Keep the screen on while the app is open (important when driving)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        viewFinder = findViewById(R.id.viewFinder)
        overlay = findViewById(R.id.overlay)
        statusText = findViewById(R.id.statusText)
        lastHazardText = findViewById(R.id.lastHazardText)
        btnTorch = findViewById(R.id.btnTorch)
        btnNight = findViewById(R.id.btnNight)
        fusedClient = LocationServices.getFusedLocationProviderClient(this)
        cameraExecutor = Executors.newSingleThreadExecutor()
        haptics = Haptics(this)

        statusText.text = statusLine("Waiting for GPS...")
        statusText.setOnClickListener {
            requireMoving = !requireMoving
            statusText.text = statusLine("Mode changed")
            Toast.makeText(
                this,
                if (requireMoving) "Drive mode: alerts only while moving"
                else "Test mode: alerts work while standing still",
                Toast.LENGTH_SHORT
            ).show()
        }

        findViewById<Button>(R.id.btnReport).setOnClickListener { reportLastHazard() }
        findViewById<Button>(R.id.btnHistory).setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        findViewById<Button>(R.id.btnAsk).setOnClickListener { openChat() }
        btnTorch.setOnClickListener { toggleTorch() }
        btnNight.setOnClickListener {
            hazardDetector.nightMode = (hazardDetector.nightMode + 1) % 3
            applyNightMode()
        }

        if (hasPermission(Manifest.permission.CAMERA)) {
            startCamera()
            requestLocationIfNeeded()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun statusLine(gps: String): String =
        "Hazards: $hazardCount\n$gps\nMode: ${if (requireMoving) "Drive" else "Test"} (tap)"

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun requestLocationIfNeeded() {
        if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
            startLocationUpdates()
        } else {
            locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L).build()
        fusedClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
    }

    private fun openChat() {
        val speed = lastLocation?.speed ?: 0f
        if (speed > 2f) {
            Toast.makeText(this, "Stop the vehicle to use the assistant", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, ChatActivity::class.java)
        lastHazard?.let {
            intent.putExtra("score", (it.score * 100).toInt())
            intent.putExtra("lat", it.lat)
            intent.putExtra("lng", it.lng)
        }
        startActivity(intent)
    }

    private fun toggleTorch() {
        val cam = camera
        if (cam == null || !cam.cameraInfo.hasFlashUnit()) {
            Toast.makeText(this, "No flashlight available", Toast.LENGTH_SHORT).show()
            return
        }
        torchOn = !torchOn
        cam.cameraControl.enableTorch(torchOn)
        btnTorch.text = if (torchOn) "Torch: On" else "Torch: Off"
    }

    private fun updateNightLabel() {
        val base = when (hazardDetector.nightMode) {
            1 -> "Night: On"
            2 -> "Night: Off"
            else -> "Night: Auto"
        }
        btnNight.text = if (hazardDetector.boostActive) "$base •" else base
    }

    // "On" also raises exposure; other modes leave exposure at normal
    private fun applyNightMode() {
        updateNightLabel()
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        if (state.isExposureCompensationSupported) {
            val upper = state.exposureCompensationRange.upper
            val index = if (hazardDetector.nightMode == 1) upper / 2 else 0
            cam.cameraControl.setExposureCompensationIndex(index)
        }
    }

    private fun reportLastHazard() {
        val h = lastHazard
        if (h == null) {
            Toast.makeText(this, "No hazard to report yet", Toast.LENGTH_SHORT).show()
            return
        }
        val time = SimpleDateFormat("dd MMM yyyy, HH:mm:ss", Locale.getDefault())
            .format(Date(h.timeMs))
        val body = String.format(
            Locale.US,
            "Road hazard (possible pothole) detected.\n\n" +
                    "Time: %s\nConfidence: %d%%\nLocation: https://maps.google.com/?q=%.6f,%.6f\n\n" +
                    "Detected automatically by a road hazard app. Please verify on site.",
            time, (h.score * 100).toInt(), h.lat, h.lng
        )
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:")
            putExtra(Intent.EXTRA_EMAIL, arrayOf(REPORT_EMAIL))
            putExtra(Intent.EXTRA_SUBJECT, "Pothole report")
            putExtra(Intent.EXTRA_TEXT, body)
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "No email app found", Toast.LENGTH_SHORT).show()
        }
    }

    // Looser than before so small or distant potholes are not ignored
    private fun passesFilters(d: Detection): Boolean {
        val area = d.box.width() * d.box.height()
        val centerY = (d.box.top + d.box.bottom) / 2f
        return area in 0.003f..0.6f && centerY > 0.25f
    }

    // Called from the camera background thread
    private fun handleDetections(list: List<Detection>) {
        val night = hazardDetector.boostActive
        val logThreshold = if (night) LOG_THRESHOLD_NIGHT else LOG_THRESHOLD
        val candidates = list.filter { passesFilters(it) && it.score >= logThreshold }
        val top = candidates.maxByOrNull { it.score }
        if (top == null) {
            consecutiveHits = 0
            return
        }

        consecutiveHits++
        if (consecutiveHits < (if (night) 2 else CONFIRM_FRAMES)) return

        // Drive mode: ignore everything unless the phone is really moving
        if (requireMoving) {
            val l = lastLocation
            if (l == null || !l.hasSpeed() || l.speed < MIN_SPEED_MS) return
        }

        val now = System.currentTimeMillis()

        if (now - lastAlertTime >= ALERT_COOLDOWN_MS) {
            lastAlertTime = now
            haptics.hazardAlert(top.score)
        }

        if (now - lastLogTime < COOLDOWN_MS) return

        val loc = lastLocation
        if (loc == null) {
            runOnUiThread { statusText.text = statusLine("Waiting for GPS...") }
            return
        }

        // Skip duplicates: same spot (within 15 m) within the last minute
        val prev = lastLoggedLocation
        if (prev != null && now - lastLogTime < DEDUP_WINDOW_MS &&
            loc.distanceTo(prev) < DEDUP_METERS
        ) return

        lastLogTime = now
        lastLoggedLocation = Location(loc)
        hazardCount++
        val inView = candidates.size
        lastHazard = HazardRecord(now, top.score, loc.latitude, loc.longitude)

        // Save the original camera frame (no boxes, no brightening) for training
        val frame = hazardDetector.latestFrame
        val photoName = if (frame != null) PhotoSaver.save(this, frame, now) else null

        val file = File(filesDir, "hazards.csv")
        if (!file.exists()) {
            file.appendText("time_ms,label,score,lat,lng,accuracy_m,photo,count\n")
        }
        val line = "$now,${top.label},${top.score},${loc.latitude},${loc.longitude}," +
                "${loc.accuracy},${photoName ?: ""},$inView"
        file.appendText(line + "\n")
        Log.d(TAG, "Saved: $line")

        val timeText = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(now))
        runOnUiThread {
            statusText.text = statusLine(String.format(Locale.US, "GPS ±%.0f m", loc.accuracy))
            lastHazardText.text = String.format(
                Locale.US, "Last: %s %d%% at %s (%d in view)\n%.5f, %.5f",
                top.label, (top.score * 100).toInt(), timeText, inView,
                loc.latitude, loc.longitude
            )
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(viewFinder.surfaceProvider)
            }

            val imageAnalysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor, hazardDetector.createImageAnalyzer())
                }

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageAnalysis
                )
                torchOn = false
                btnTorch.text = "Torch: Off"
                applyNightMode()
            } catch (exc: Exception) {
                Log.e(TAG, "Use case binding failed", exc)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDestroy() {
        super.onDestroy()
        fusedClient.removeLocationUpdates(locationCallback)
        cameraExecutor.shutdown()
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val LOG_THRESHOLD = 0.6f          // min confidence in daylight
        private const val LOG_THRESHOLD_NIGHT = 0.5f    // min confidence when night boost is active
        private const val COOLDOWN_MS = 3000L           // one GPS log per 3 seconds at most
        private const val ALERT_COOLDOWN_MS = 2000L     // vibrate at most every 2 seconds
        private const val CONFIRM_FRAMES = 3            // frames in a row needed in daylight
        private const val DEFAULT_REQUIRE_MOVING = true // Drive mode on start (tap status box to switch)
        private const val MIN_SPEED_MS = 1.5f           // about 5 km/h
        private const val DEDUP_METERS = 15f            // same-pothole distance
        private const val DEDUP_WINDOW_MS = 60000L      // same-pothole time window

        // TODO: replace with your local authority's real complaint address
        private const val REPORT_EMAIL = "rajsampark@rajasthan.gov.in"
    }
}