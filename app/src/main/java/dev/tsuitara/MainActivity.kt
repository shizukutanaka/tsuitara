package dev.tsuitara

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import dev.tsuitara.data.DistanceMath
import dev.tsuitara.data.GeofencePlanner
import dev.tsuitara.data.PlaceReminder
import dev.tsuitara.data.ReminderCodec
import dev.tsuitara.data.ReminderStore
import dev.tsuitara.data.TriggerKind
import dev.tsuitara.geo.GeofenceScheduler
import dev.tsuitara.geo.MonitoringRestore
import dev.tsuitara.geo.NotificationHelper
import dev.tsuitara.geo.RegistrationReport
import dev.tsuitara.ui.OfflinePinView
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var store: ReminderStore
    private lateinit var scheduler: GeofenceScheduler
    private lateinit var listContainer: LinearLayout
    private lateinit var statusView: TextView
    private var places: List<PlaceReminder> = emptyList()
    private var lastReport: RegistrationReport? = null
    private var pendingExportJson: String? = null
    private var reportedLoadErrors: List<String> = emptyList()
    private var backgroundPromptShown = false
    private var locationModeReceiver: BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ReminderStore(this)
        scheduler = GeofenceScheduler(this)
        buildLayout()
        requestNeededPermissions()
    }

    private fun buildLayout() {
        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        scroll.addView(root)
        root.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 28f
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = getString(R.string.tagline)
            textSize = 16f
            gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = getString(R.string.privacy_note)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(12))
        })
        statusView = TextView(this).apply {
            textSize = 14f
            setPadding(0, 0, 0, dp(10))
        }
        root.addView(statusView)
        root.addView(actionRow(listOf(R.string.add_current to { addCurrentPlace() }, R.string.add_pin to { showPinChooser() })))
        root.addView(actionRow(listOf(R.string.add_search to { showSearchDialog() }, R.string.export_json to { startExport() })))
        val importButtonRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        importButtonRow.addView(Button(this).apply {
            text = getString(R.string.import_json)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { startImport() }
        })
        root.addView(importButtonRow)
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, 0)
        }
        root.addView(listContainer)
        setContentView(scroll)
    }

    private fun actionRow(actions: List<Pair<Int, () -> Unit>>): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.forEachIndexed { index, action ->
            row.addView(Button(this).apply {
                text = getString(action.first)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index < actions.lastIndex) marginEnd = dp(6)
                }
                setOnClickListener { action.second() }
            })
        }
        return row
    }

    private fun refreshData(forceGeofenceRestore: Boolean = false) {
        places = store.load()
        lastReport = scheduler.refresh(places, force = forceGeofenceRestore)
        render()
        val report = lastReport
        if (report != null && (report.failedIds.isNotEmpty() || report.missingPermission)) {
            toast(R.string.fence_error)
        }
        val loadErrors = store.lastLoadErrors
        if (loadErrors.isNotEmpty() && loadErrors != reportedLoadErrors) {
            toast(getString(R.string.load_warning, loadErrors.size))
        }
        reportedLoadErrors = loadErrors
    }

    private fun render() {
        val report = lastReport
        val plan = report?.plan ?: GeofencePlanner.build(places)
        statusView.text = when {
            plan.overflow.isNotEmpty() -> getString(
                R.string.limit_warning,
                plan.monitorable.size,
                plan.monitorable.size + plan.overflow.size,
                plan.overflow.size
            )
            backgroundLocationMissing() -> getString(R.string.background_missing)
            else -> getString(R.string.privacy_note)
        }
        listContainer.removeAllViews()
        if (places.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = getString(R.string.empty_places)
                textSize = 16f
                setPadding(dp(8), dp(20), dp(8), dp(20))
                gravity = Gravity.CENTER
            })
            return
        }
        places.sortedByDescending { it.updatedAtEpochMs }.forEach { place ->
            listContainer.addView(placeCard(place, plan.overflow.any { it.id == place.id }))
        }
    }

    private fun placeCard(place: PlaceReminder, overflow: Boolean): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
            setBackgroundColor(if (place.paused || overflow) 0xfff1f1f1.toInt() else 0xffe8f1fb.toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        card.addView(TextView(this).apply {
            text = place.name
            textSize = 19f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        val triggerLabel = triggerLabel(place.trigger)
        val state = getString(
            when {
                place.paused -> R.string.paused
                overflow -> R.string.not_monitored
                else -> R.string.monitoring
            }
        )
        card.addView(TextView(this).apply {
            text = getString(R.string.place_summary, triggerLabel, place.radiusMeters.toInt(), state)
            textSize = 14f
        })
        card.addView(TextView(this).apply {
            text = "${getString(R.string.latitude)} ${formatCoordinate(place.latitude)} / ${getString(R.string.longitude)} ${formatCoordinate(place.longitude)}"
            textSize = 13f
        })
        card.addView(TextView(this).apply {
            text = getString(R.string.memo_count, place.memos.size) + if (place.memos.isNotEmpty()) ": " + place.memos.joinToString(" / ") { it.text } else ""
            textSize = 14f
            setPadding(0, dp(4), 0, dp(4))
        })
        card.addView(buttonRow(listOf(
            getString(R.string.edit) to { showPlaceEditor(place, place.latitude, place.longitude) },
            getString(R.string.memos) to { showMemoEditor(place) },
            getString(R.string.test_notify) to {
                NotificationHelper(this).sendTest(place)
                toast(R.string.test_sent)
            }
        )))
        card.addView(buttonRow(listOf(
            getString(if (place.paused) R.string.resume else R.string.pause) to {
                store.setPaused(place.id, !place.paused)
                refreshData()
            },
            getString(R.string.delete) to { confirmDelete(place) }
        )))
        return card
    }

    private fun buttonRow(actions: List<Pair<String, () -> Unit>>): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.forEachIndexed { index, action ->
            row.addView(Button(this).apply {
                text = action.first
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index < actions.lastIndex) marginEnd = dp(4)
                }
                setOnClickListener { action.second() }
            })
        }
        return row
    }

    private fun addCurrentPlace() {
        if (!hasFineLocation()) {
            requestNeededPermissions()
            toast(R.string.permission_needed)
            return
        }
        toast(R.string.locating)
        val manager = getSystemService(LocationManager::class.java)
        val immediate = manager.getProviders(true).mapNotNull { provider ->
            try {
                manager.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                null
            }
        }.maxByOrNull { it.time }
        if (immediate != null && System.currentTimeMillis() - immediate.time < 120_000L) {
            showPlaceEditor(null, immediate.latitude, immediate.longitude)
            return
        }
        requestCurrentLocation(manager)
    }

    private fun requestCurrentLocation(manager: LocationManager) {
        var finished = false
        fun deliver(location: Location) {
            if (finished) return
            finished = true
            showPlaceEditor(null, location.latitude, location.longitude)
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                try {
                    manager.removeUpdates(this)
                } catch (_: SecurityException) {
                }
                deliver(location)
            }
        }
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        var requested = false
        providers.forEach { provider ->
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    manager.getCurrentLocation(provider, null, mainExecutor) { location ->
                        if (location != null) deliver(location)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                }
                requested = true
            } catch (_: Exception) {
            }
        }
        Handler(Looper.getMainLooper()).postDelayed({
            if (!finished) {
                finished = true
                try {
                    manager.removeUpdates(listener)
                } catch (_: Exception) {
                }
                toast(if (requested) R.string.location_unavailable else R.string.permission_needed)
            }
        }, 9000L)
    }

    private fun showPinChooser() {
        val initial = bestLastKnownLocation()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), 0)
        }
        layout.addView(TextView(this).apply {
            text = getString(R.string.offline_chart_note)
            textSize = 13f
        })
        val coordinateLabel = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(4))
        }
        val pinView = OfflinePinView(this).apply {
            centerLatitude = initial?.latitude ?: 35.681236
            centerLongitude = initial?.longitude ?: 139.767125
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(330))
            onPinChanged = { lat, lon ->
                coordinateLabel.text = "${formatCoordinate(lat)} , ${formatCoordinate(lon)}"
            }
        }
        coordinateLabel.text = "${formatCoordinate(pinView.centerLatitude)} , ${formatCoordinate(pinView.centerLongitude)}"
        layout.addView(pinView)
        layout.addView(coordinateLabel)
        layout.addView(buttonRow(listOf(
            getString(R.string.zoom_in) to { pinView.zoom(0.5) },
            getString(R.string.zoom_out) to { pinView.zoom(2.0) }
        )))
        AlertDialog.Builder(this)
            .setTitle(R.string.pin_title)
            .setView(layout)
            .setPositiveButton(R.string.use_pin) { _, _ ->
                showPlaceEditor(null, pinView.centerLatitude, pinView.centerLongitude)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showSearchDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.search_query)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val padding = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), 0)
            addView(input)
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.search_privacy_note)
                textSize = 12f
                setPadding(0, dp(8), 0, 0)
            })
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.add_search)
            .setView(padding)
            .setPositiveButton(R.string.add_search) { _, _ ->
                val query = input.text.toString().trim()
                if (query.isNotEmpty()) searchPlace(query)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    @Suppress("DEPRECATION")
    private fun searchPlace(query: String) {
        toast(R.string.searching)
        Thread {
            var searchFailed = false
            val result = try {
                if (!Geocoder.isPresent()) {
                    searchFailed = true
                    null
                } else {
                    Geocoder(this).getFromLocationName(query, 5)
                }
            } catch (_: Exception) {
                searchFailed = true
                null
            }
            runOnUiThread {
                if (searchFailed) {
                    toast(R.string.search_error)
                    return@runOnUiThread
                }
                if (result.isNullOrEmpty()) {
                    toast(R.string.search_none)
                    return@runOnUiThread
                }
                val usableResults = result.mapNotNull { address ->
                    val coordinates = DistanceMath.locationReferenceOrNull(
                        if (address.hasLatitude()) address.latitude else null,
                        if (address.hasLongitude()) address.longitude else null
                    ) ?: return@mapNotNull null
                    address to coordinates
                }
                if (usableResults.isEmpty()) {
                    toast(R.string.search_unusable)
                    return@runOnUiThread
                }
                if (usableResults.size != result.size) toast(R.string.search_unusable)
                val labels = usableResults.map { (address, coordinates) ->
                    address.getAddressLine(0)
                        ?: address.featureName
                        ?: "${formatCoordinate(coordinates.latitude)}, ${formatCoordinate(coordinates.longitude)}"
                }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle(R.string.choose_result)
                    .setItems(labels) { _, which ->
                        val coordinates = usableResults[which].second
                        showPlaceEditor(null, coordinates.latitude, coordinates.longitude)
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }.start()
    }

    private fun showPlaceEditor(existing: PlaceReminder?, latitude: Double, longitude: Double) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(4), dp(18), 0)
        }
        val nameInput = EditText(this).apply {
            hint = getString(R.string.place_name)
            filters = arrayOf(InputFilter.LengthFilter(PlaceReminder.MAX_NAME_CHARS))
            setText(existing?.name ?: getString(R.string.created_default_name, places.size + 1))
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val radiusInput = EditText(this).apply {
            hint = getString(R.string.radius_m)
            setText(DistanceMath.editableRadius(existing?.radiusMeters ?: PlaceReminder.DEFAULT_RADIUS_METERS))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val latInput = EditText(this).apply {
            hint = getString(R.string.latitude)
            setText(DistanceMath.editableCoordinate(existing?.latitude ?: latitude))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        }
        val lonInput = EditText(this).apply {
            hint = getString(R.string.longitude)
            setText(DistanceMath.editableCoordinate(existing?.longitude ?: longitude))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        }
        val triggerLabels = listOf(
            getString(R.string.trigger_arrive),
            getString(R.string.trigger_leave),
            getString(R.string.trigger_both)
        )
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, triggerLabels).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(
                when (existing?.trigger ?: TriggerKind.ARRIVE) {
                    TriggerKind.ARRIVE -> 0
                    TriggerKind.LEAVE -> 1
                    TriggerKind.BOTH -> 2
                }
            )
        }
        layout.addView(label(R.string.place_name))
        layout.addView(nameInput)
        layout.addView(label(R.string.radius_m))
        layout.addView(radiusInput)
        layout.addView(label(R.string.latitude))
        layout.addView(latInput)
        layout.addView(label(R.string.longitude))
        layout.addView(lonInput)
        layout.addView(label(R.string.trigger))
        layout.addView(spinner)
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) R.string.add_current else R.string.edit)
            .setView(layout)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = nameInput.text.toString().trim()
                val lat = DistanceMath.parseLatitudeInput(latInput.text.toString())
                val lon = DistanceMath.parseLongitudeInput(lonInput.text.toString())
                val radius = DistanceMath.parseRadiusInput(radiusInput.text.toString())
                if (name.isEmpty() || lat == null || lon == null || radius == null) {
                    toast(R.string.invalid_place)
                    return@setOnClickListener
                }
                val trigger = when (spinner.selectedItemPosition) {
                    1 -> TriggerKind.LEAVE
                    2 -> TriggerKind.BOTH
                    else -> TriggerKind.ARRIVE
                }
                val saved = if (existing == null) {
                    store.newPlace(name, lat, lon, radius, trigger)
                } else {
                    existing.copy(
                        name = name,
                        latitude = lat,
                        longitude = lon,
                        radiusMeters = radius,
                        trigger = trigger,
                        lastObservedInside = if (
                            existing.latitude == lat &&
                            existing.longitude == lon &&
                            existing.radiusMeters == radius
                        ) {
                            existing.lastObservedInside
                        } else {
                            null
                        }
                    )
                }
                store.upsert(saved)
                refreshData()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun showMemoEditor(place: PlaceReminder) {
        val input = EditText(this).apply {
            hint = getString(R.string.notes_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 5
            gravity = Gravity.TOP
            setText(place.memos.joinToString("\n") { it.text })
        }
        val padding = LinearLayout(this).apply {
            setPadding(dp(18), dp(4), dp(18), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.memos)
            .setView(padding)
            .setPositiveButton(R.string.save) { _, _ ->
                val existingByText = place.memos.associateBy { it.text }
                val memos = input.text.toString().lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map { text -> existingByText[text] ?: store.newMemo(text) }
                store.upsert(place.copy(memos = memos))
                refreshData()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(place: PlaceReminder) {
        AlertDialog.Builder(this)
            .setTitle(place.name)
            .setMessage(R.string.confirm_delete)
            .setPositiveButton(R.string.yes_delete) { _, _ ->
                store.delete(place.id)
                refreshData()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun startExport() {
        pendingExportJson = store.exportJson()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "tsuitara-backup.json")
        }
        startActivityForResult(intent, REQUEST_EXPORT)
    }

    private fun startImport() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, REQUEST_IMPORT)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri: Uri = data.data ?: return
        when (requestCode) {
            REQUEST_EXPORT -> exportToUri(uri)
            REQUEST_IMPORT -> importFromUri(uri)
        }
    }

    private fun exportToUri(uri: Uri) {
        val json = pendingExportJson ?: return
        try {
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(json) }
                ?: throw IllegalStateException("No output stream")
            toast(R.string.export_done)
        } catch (_: Exception) {
            toast(R.string.export_failed)
        } finally {
            pendingExportJson = null
        }
    }

    private fun importFromUri(uri: Uri) {
        try {
            val json = contentResolver.openInputStream(uri)?.use { ReminderCodec.readUtf8Bounded(it) }
                ?: throw IllegalStateException("No input stream")
            val outcome = store.importJson(json)
            refreshData()
            if (outcome.places.isEmpty()) toast(R.string.import_failed)
            else toast(getString(R.string.import_result, outcome.places.size, outcome.errors.size))
        } catch (_: Exception) {
            toast(R.string.import_failed)
        }
    }

    private fun requestNeededPermissions() {
        val requests = mutableListOf<String>()
        if (!hasFineLocation()) {
            requests.add(Manifest.permission.ACCESS_FINE_LOCATION)
            requests.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requests.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (requests.isNotEmpty()) requestPermissions(requests.toTypedArray(), REQUEST_FOREGROUND_PERMISSIONS)
        else requestBackgroundPermissionIfNeeded()
    }

    private fun requestBackgroundPermissionIfNeeded() {
        if (!backgroundLocationMissing()) return
        if (Build.VERSION.SDK_INT >= 30) {
            if (!backgroundPromptShown) {
                backgroundPromptShown = true
                AlertDialog.Builder(this)
                    .setTitle(R.string.background_location_title)
                    .setMessage(R.string.background_location_message)
                    .setPositiveButton(R.string.open_settings) { _, _ -> openAppSettings() }
                    .setNegativeButton(R.string.not_now, null)
                    .show()
            }
        } else {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQUEST_BACKGROUND_PERMISSION)
        }
    }

    private fun backgroundLocationMissing(): Boolean =
        Build.VERSION.SDK_INT >= 29 &&
            hasFineLocation() &&
            checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED

    private fun openAppSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
        )
    }

    override fun onResume() {
        super.onResume()
        registerLocationModeReceiver()
        if (::store.isInitialized) refreshData(forceGeofenceRestore = true)
    }

    override fun onPause() {
        locationModeReceiver?.let { unregisterReceiver(it) }
        locationModeReceiver = null
        super.onPause()
    }

    private fun registerLocationModeReceiver() {
        if (locationModeReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (MonitoringRestore.shouldRestoreLocationMode(intent.action, locationEnabled(intent))) {
                    refreshData(forceGeofenceRestore = true)
                }
            }
        }
        registerReceiver(receiver, IntentFilter(LocationManager.MODE_CHANGED_ACTION))
        locationModeReceiver = receiver
    }

    private fun locationEnabled(intent: Intent): Boolean {
        if (Build.VERSION.SDK_INT >= 30 && intent.hasExtra(LocationManager.EXTRA_LOCATION_ENABLED)) {
            return intent.getBooleanExtra(LocationManager.EXTRA_LOCATION_ENABLED, true)
        }
        if (Build.VERSION.SDK_INT >= 28) {
            return getSystemService(LocationManager::class.java).isLocationEnabled
        }
        @Suppress("DEPRECATION")
        return Settings.Secure.getInt(
            contentResolver,
            Settings.Secure.LOCATION_MODE,
            Settings.Secure.LOCATION_MODE_OFF
        ) != Settings.Secure.LOCATION_MODE_OFF
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_FOREGROUND_PERMISSIONS) requestBackgroundPermissionIfNeeded()
        if (!hasFineLocation()) toast(R.string.permission_needed)
        refreshData()
    }

    private fun hasFineLocation(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun bestLastKnownLocation(): Location? {
        if (!hasFineLocation()) return null
        val manager = getSystemService(LocationManager::class.java)
        return try {
            manager.getProviders(true).mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun label(textRes: Int): TextView = TextView(this).apply {
        text = getString(textRes)
        textSize = 13f
        setPadding(0, dp(8), 0, 0)
    }

    private fun triggerLabel(trigger: TriggerKind): String = getString(
        when (trigger) {
            TriggerKind.ARRIVE -> R.string.trigger_arrive
            TriggerKind.LEAVE -> R.string.trigger_leave
            TriggerKind.BOTH -> R.string.trigger_both
        }
    )

    private fun formatCoordinate(value: Double): String = String.format(Locale.US, "%.6f", value)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(messageRes: Int) {
        Toast.makeText(this, messageRes, Toast.LENGTH_LONG).show()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val REQUEST_EXPORT = 41
        private const val REQUEST_IMPORT = 42
        private const val REQUEST_FOREGROUND_PERMISSIONS = 43
        private const val REQUEST_BACKGROUND_PERMISSION = 44
    }
}
