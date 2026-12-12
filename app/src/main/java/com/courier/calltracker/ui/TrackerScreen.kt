package com.courier.calltracker.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.courier.calltracker.data.CustomerDao
import com.courier.calltracker.data.CustomerEntity
import com.courier.calltracker.data.CustomerStatus
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class TabSpec(val title: String, val status: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackerScreen(
    dao: CustomerDao,
    focusedCustomerId: Long? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allCustomers by dao.observeAll().collectAsState(initial = emptyList())

    val tabs = remember {
        listOf(
            TabSpec("إعادة اتصال", CustomerStatus.PENDING_RETRY),
            TabSpec("بانتظار الموقع", CustomerStatus.WAITING_LOCATION),
            TabSpec("كنسل شفهياً", CustomerStatus.VERBAL_CANCEL),
            TabSpec("مكتمل 3/3", CustomerStatus.COMPLETED_3X),
            TabSpec("تم التسليم", CustomerStatus.DELIVERED)
        )
    }

    var selectedTabIndex by remember { mutableStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }
    var noteTargetCustomer by remember { mutableStateOf<CustomerEntity?>(null) }

    val currentStatus = tabs[selectedTabIndex].status
    val filteredList = allCustomers.filter { item ->
        val matchesTab = item.status == currentStatus
        val matchesQuery = searchQuery.isBlank() || item.phoneNumber.contains(searchQuery.trim())
        val matchesFocus = focusedCustomerId == null || item.id == focusedCustomerId || currentStatus != CustomerStatus.PENDING_RETRY
        matchesTab && matchesQuery && matchesFocus
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "متابع المندوب (${allCustomers.size})",
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
                    TextButton(onClick = { showAddDialog = true }) {
                        Text("+ رقم")
                    }
                    TextButton(onClick = {
                        scope.launch { dao.clearAll() }
                    }) {
                        Text("تصفير", color = Color(0xFFC62828))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                placeholder = { Text("بحث برقم العميل...") },
                singleLine = true
            )

            ScrollableTabRow(selectedTabIndex = selectedTabIndex) {
                tabs.forEachIndexed { index, tab ->
                    val count = allCustomers.count { it.status == tab.status }
                    Tab(
                        selected = selectedTabIndex == index,
                        onClick = { selectedTabIndex = index },
                        text = { Text("${tab.title} ($count)") }
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filteredList, key = { it.id }) { customer ->
                    CustomerCard(
                        customer = customer,
                        onCallClick = { dialNumber(context, customer.phoneNumber) },
                        onWhatsAppLocation = {
                            openWhatsApp(
                                context,
                                customer.phoneNumber,
                                "السلام عليكم، معك مندوب التوصيل. فضلاً أرسل موقعك الحالي لتسليم شحنتك."
                            )
                        },
                        onMarkVerbalCancel = {
                            scope.launch {
                                dao.update(
                                    customer.copy(
                                        status = CustomerStatus.VERBAL_CANCEL,
                                        quickNote = "كنسل شفهياً - لا يتصل به",
                                        nextRetryTimestamp = null,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                            }
                        },
                        onMarkWaitingLocation = {
                            val now = System.currentTimeMillis()
                            scope.launch {
                                dao.update(
                                    customer.copy(
                                        status = CustomerStatus.WAITING_LOCATION,
                                        quickNote = "وعد بإرسال الموقع - بانتظار الإرسال",
                                        locationPromisedAt = now,
                                        nextRetryTimestamp = null,
                                        updatedAt = now
                                    )
                                )
                            }
                        },
                        onOpenNoteDialog = { noteTargetCustomer = customer },
                        onMarkDelivered = {
                            scope.launch {
                                dao.update(
                                    customer.copy(
                                        status = CustomerStatus.DELIVERED,
                                        nextRetryTimestamp = null,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                            }
                        }
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        var phoneInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("إضافة رقم سريع") },
            text = {
                OutlinedTextField(
                    value = phoneInput,
                    onValueChange = { phoneInput = it },
                    placeholder = { Text("05xxxxxxxx") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    val cleaned = phoneInput.replace(Regex("[^+0-9]"), "")
                    if (cleaned.isNotBlank()) {
                        scope.launch {
                            dao.insert(
                                CustomerEntity(
                                    phoneNumber = cleaned,
                                    status = CustomerStatus.PENDING_RETRY,
                                    quickNote = "مضاف يدوياً"
                                )
                            )
                        }
                    }
                    showAddDialog = false
                }) {
                    Text("إضافة")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) { Text("إلغاء") }
            }
        )
    }

    noteTargetCustomer?.let { target ->
        var noteText by remember(target.id) { mutableStateOf(target.quickNote) }
        AlertDialog(
            onDismissRequest = { noteTargetCustomer = null },
            title = { Text("ملاحظة فورية لـ ${target.phoneNumber}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = false,
                            onClick = { noteText = "كنسل شفهياً - لا يتصل به" },
                            label = { Text("كنسل") }
                        )
                        FilterChip(
                            selected = false,
                            onClick = { noteText = "بيرسل الموقع - بانتظار الإرسال" },
                            label = { Text("بيرسل الموقع") }
                        )
                    }
                    OutlinedTextField(
                        value = noteText,
                        onValueChange = { noteText = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("اكتب ملاحظة سريعة...") }
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val nextStatus = when {
                        noteText.contains("كنسل") -> CustomerStatus.VERBAL_CANCEL
                        noteText.contains("الموقع") -> CustomerStatus.WAITING_LOCATION
                        else -> target.status
                    }
                    scope.launch {
                        dao.update(
                            target.copy(
                                quickNote = noteText.trim(),
                                status = nextStatus,
                                nextRetryTimestamp = if (nextStatus == CustomerStatus.PENDING_RETRY) target.nextRetryTimestamp else null,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                    }
                    noteTargetCustomer = null
                }) {
                    Text("حفظ")
                }
            },
            dismissButton = {
                TextButton(onClick = { noteTargetCustomer = null }) { Text("إغلاق") }
            }
        )
    }
}

@Composable
private fun CustomerCard(
    customer: CustomerEntity,
    onCallClick: () -> Unit,
    onWhatsAppLocation: () -> Unit,
    onMarkVerbalCancel: () -> Unit,
    onMarkWaitingLocation: () -> Unit,
    onOpenNoteDialog: () -> Unit,
    onMarkDelivered: () -> Unit
) {
    val containerColor = when (customer.status) {
        CustomerStatus.VERBAL_CANCEL -> Color(0xFFFFEBEE)
        CustomerStatus.WAITING_LOCATION -> Color(0xFFFFF8E1)
        CustomerStatus.COMPLETED_3X -> Color(0xFFF3E5F5)
        CustomerStatus.DELIVERED -> Color(0xFFE8F5E9)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = customer.phoneNumber,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "محاولات: ${customer.attemptsCount}/${customer.maxAttempts}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (customer.quickNote.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "ملاحظة: ${customer.quickNote}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
            }

            customer.nextRetryTimestamp?.let { retryAt ->
                if (customer.status == CustomerStatus.PENDING_RETRY) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "إعادة الاتصال التالية: ${formatTime(retryAt)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            customer.locationPromisedAt?.let { promisedAt ->
                if (customer.status == CustomerStatus.WAITING_LOCATION) {
                    val elapsedMinutes = ((System.currentTimeMillis() - promisedAt) / 60_000L).coerceAtLeast(0L)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "وعد بإرسال الموقع منذ $elapsedMinutes دقيقة",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onMarkVerbalCancel,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text("كنسل", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onMarkWaitingLocation,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text("بيرسل موقع", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onOpenNoteDialog,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text("ملاحظة", maxLines = 1)
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(
                    onClick = onCallClick,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1565C0))
                ) {
                    Text("اتصال")
                }
                Button(
                    onClick = onWhatsAppLocation,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                ) {
                    Text("واتساب موقع")
                }
                OutlinedButton(
                    onClick = onMarkDelivered,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("تم التسليم")
                }
            }
        }
    }
}

private fun dialNumber(context: Context, phone: String) {
    val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$phone"))
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}

private fun openWhatsApp(context: Context, phone: String, message: String) {
    val cleanDigits = phone.replace(Regex("[^0-9]"), "")
    val intlNumber = when {
        cleanDigits.startsWith("966") -> cleanDigits
        cleanDigits.startsWith("05") && cleanDigits.length == 10 -> "966${cleanDigits.drop(1)}"
        else -> cleanDigits
    }
    val encodedMsg = URLEncoder.encode(message, "UTF-8")
    val uri = Uri.parse("https://wa.me/$intlNumber?text=$encodedMsg")
    val intent = Intent(Intent.ACTION_VIEW, uri)
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}

private fun formatTime(timestampMs: Long): String {
    val sdf = SimpleDateFormat("hh:mm a", Locale.getDefault())
    return sdf.format(Date(timestampMs))
}
