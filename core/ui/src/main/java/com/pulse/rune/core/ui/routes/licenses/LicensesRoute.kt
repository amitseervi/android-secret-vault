package com.pulse.rune.core.ui.routes.licenses

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pulse.rune.core.ui.R
import com.pulse.rune.core.ui.analytics.TrackScreen
import com.pulse.rune.mysecret.analytics.api.Analytics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import timber.log.Timber

// Name of the asset written at build time by the pulse.rune.licences plugin.
private const val LICENSES_ASSET = "open_source_licenses.json"

private data class LicenseEntry(val name: String, val artifact: String, val url: String, val licenses: List<Pair<String, String>>)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesRoute(onBack: () -> Unit, analytics: Analytics) {
    TrackScreen(analytics, "OpenSourceLicenses")
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    // null = still loading
    val entries by produceState<List<LicenseEntry>?>(initialValue = null) {
        value = withContext(Dispatchers.IO) { loadEntries(context) }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.open_source_licenses)) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Default.ArrowBack, contentDescription = "Back")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                navigationIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        )
    }) { padding ->
        val list = entries
        when {
            list == null -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }

            list.isEmpty() -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.open_source_licenses_empty), modifier = Modifier.padding(32.dp))
            }

            else -> LazyColumn(modifier = Modifier.padding(padding).fillMaxSize()) {
                item {
                    Text(
                        stringResource(R.string.open_source_licenses_intro),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
                items(list, key = { it.artifact }) { entry ->
                    val link = entry.licenses.firstOrNull { it.second.isNotBlank() }?.second
                        ?: entry.url.takeIf { it.isNotBlank() }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = link != null) {
                                runCatching { uriHandler.openUri(link!!) }
                                    .onFailure { Timber.w(it, "LicensesRoute: could not open %s", link) }
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Text(entry.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            entry.artifact,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val licenseNames = entry.licenses.map { it.first }.filter { it.isNotBlank() }.joinToString()
                        val unknownLicense = stringResource(R.string.open_source_license_unknown)
                        Text(
                            text = licenseNames.ifEmpty { unknownLicense },
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

private fun loadEntries(context: Context): List<LicenseEntry> = try {
    val json = context.assets.open(LICENSES_ASSET).bufferedReader().use { it.readText() }
    val array = JSONArray(json)
    List(array.length()) { i ->
        val o = array.getJSONObject(i)
        val licences = o.optJSONArray("licenses") ?: JSONArray()
        LicenseEntry(
            name = o.optString("name"),
            artifact = o.optString("artifact"),
            url = o.optString("url"),
            licenses = List(licences.length()) { j ->
                val l = licences.getJSONObject(j)
                l.optString("name") to l.optString("url")
            }
        )
    }
} catch (e: Exception) {
    Timber.e(e, "LicensesRoute: failed to load %s", LICENSES_ASSET)
    emptyList()
}
