package app.medicationtracker

import androidx.compose.runtime.Composable

@Composable
internal fun LocalServerSettings(activity: MainActivity, onLocalChanged: (TrackerData) -> Unit) = Unit

@Composable
internal fun ObserveBackgroundSync(activity: MainActivity, onChanged: (TrackerData) -> Unit) = Unit
