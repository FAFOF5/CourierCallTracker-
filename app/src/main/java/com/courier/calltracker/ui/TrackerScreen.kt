package com.courier.calltracker.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.courier.calltracker.data.AppDatabase
import com.courier.calltracker.data.AppSettingsStore
import com.courier.calltracker.data.CustomerDao
import com.courier.calltracker.data.CustomerEntity
import com.courier.calltracker.data.CustomerStatus
import com.courier.calltracker.data.OverlaySizeMode
import com.courier.calltracker.data.ThemeModeOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private enum class MainSection(val title: String) {
    ALL("الكل"),
    AREAS("المناطق"),
    ATTEMPTS("محاولات لم يرد"),
    SCHEDULED("موعد محدد"),
    WAITING_LOCATION("بانتظار الموقع"),
    MEETING("مقابلة"),
    VERBAL_CANCEL("كنسل شفهياً"),
    COMPLETED("مكتمل المحاولات"),
    DELIVERED("تم التسليم")
}

private const val DAY_MODE_ALL = "__ALL_DAYS__"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackerScreen(
    dao: CustomerDao,
    settings: AppSettingsStore,
    focusedCustomerId: Long? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allCustomers by dao.observeAll().collectAsState(initial = emptyList())

    val todayKey = remember { CustomerEntity.formatDayKey(System.currentTimeMillis()) }
    var selectedDayKey by remember { mutableStateOf(todayKey) }

    val previousDays = remember(allCustomers, todayKey) {
        allCustomers
            .map { it.dayKey }
            .filter { it.isNotBlank() && it != todayKey }
            .distinct()
            .sortedDescending()
    }

    LaunchedEffect(allCustomers) {
        val nextMap = HashMap<String, CustomerEntity>(allCustomers.size + 16)
        for (item in allCustomers) {
            nextMap[item.phoneNumber] = item
        }
        AppDatabase.fastMemoryCache.clear()
        AppDatabase.fastMemoryCache.putAll(nextMap)
    }

    val dayCustomers = remember(allCustomers, selectedDayKey) {
        if (selectedDayKey == DAY_MODE_ALL) allCustomers
        else allCustomers.filter { it.dayKey == selectedDayKey }
    }

    // حساب عدد الشحنات لكل رقم في اليوم لتنبيه تعدد الشحنات
    val shipmentsPerPhoneInDay = remember(dayCustomers) {
        val counts = HashMap<String, Int>()
        for (c in dayCustomers) {
            val key = c.phoneNumber.takeLast(9).ifBlank { c.phoneNumber }
            counts[key] = (counts[key] ?: 0) + 1
        }
        counts
    }

    var selectedSection by remember { mutableStateOf(MainSection.ALL) }
    var selectedAttemptSubTab by remember { mutableStateOf(-1) }
    var selectedAreaIndex by remember { mutableStateOf(0) }
    var selectedAreaCallSubTab by remember { mutableStateOf(-1) }
    var urgentOnlyFilter by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    var showSettingsDialog by remember { mutableStateOf(false) }
    var showAddBulkDialog by remember { mutableStateOf(false) }
    var showSummaryDialog by remember { mutableStateOf(false) }
    var showConfirmResetDialog by remember { mutableStateOf(false) }
    var noteTarget by remember { mutableStateOf<CustomerEntity?>(null) }
    var meetingTarget by remember { mutableStateOf<CustomerEntity?>(null) }
    var scheduleTarget by remember { mutableStateOf<CustomerEntity?>(null) }
    var editTarget by remember { mutableStateOf<CustomerEntity?>(null) }
    var resetCardTarget by remember { mutableStateOf<CustomerEntity?>(null) }
    var whatsappTarget by remember { mutableStateOf<CustomerEntity?>(null) }
    var areaAssignTarget by remember { mutableStateOf<CustomerEntity?>(null) }
    var orderDetailsTarget by remember { mutableStateOf<CustomerEntity?>(null) }

    var sequentialActive by remember { mutableStateOf(false) }
    var sequentialQueueIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var sequentialIndex by remember { mutableStateOf(0) }
    var baselineTimestamp by remember { mutableStateOf(0L) }

    fun copyText(label: String, text: String) {
        if (text.isBlank()) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "تم نسخ $label", Toast.LENGTH_SHORT).show()
    }

    fun savePhoneToContacts(customer: CustomerEntity) {
        val intent = Intent(ContactsContract.Intents.Insert.ACTION_INSERT).apply {
            type = ContactsContract.RawContacts.CONTENT_TYPE
            putExtra(ContactsContract.Intents.Insert.PHONE, customer.phoneNumber)
            if (customer.contactName.isNotBlank()) {
                putExtra(ContactsContract.Intents.Insert.NAME, customer.contactName)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(context, "تعذر فتح شاشة جهات الاتصال", Toast.LENGTH_SHORT).show()
        }
    }

    fun refreshContactsAndCache() {
        scope.launch {
            val hasContactsPerm = ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_CONTACTS
            ) == PackageManager.PERMISSION_GRANTED

            val contactsMap: Map<String, String> = if (hasContactsPerm) {
                withContext(Dispatchers.IO) { loadPhoneContactsMap(context) }
            } else {
                emptyMap()
            }

            withContext(Dispatchers.IO) {
                val currentList = dao.getAllOnce()
                val nextCache = HashMap<String, CustomerEntity>(currentList.size + 16)
                for (cust in currentList) {
                    val matchedName: String? = contactsMap[cust.phoneNumber]
                        ?: contactsMap[cust.phoneNumber.takeLast(9)]
                    val finalName = if (!matchedName.isNullOrBlank()) matchedName else cust.contactName
                    val updated = if (finalName.isNotBlank() && finalName != cust.contactName) {
                        val copyObj = cust.copy(contactName = finalName)
                        dao.update(copyObj)
                        copyObj
                    } else {
                        cust
                    }
                    nextCache[updated.phoneNumber] = updated
                }
                AppDatabase.fastMemoryCache.clear()
                AppDatabase.fastMemoryCache.putAll(nextCache)
            }
            Toast.makeText(context, "تم التحديث ومزامنة الأسماء", Toast.LENGTH_SHORT).show()
        }
    }

    val activeAreaName = settings.areas.getOrNull(
        selectedAreaIndex.coerceIn(0, (settings.areas.size - 1).coerceAtLeast(0))
    ) ?: ""

    val attemptCustomers = remember(dayCustomers) {
        dayCustomers.filter { it.status == CustomerStatus.PENDING_RETRY }
    }

    val dueScheduledCount = remember(dayCustomers) {
        val now = System.currentTimeMillis()
        dayCustomers.count {
            it.status == CustomerStatus.SCHEDULED_PICKUP &&
                it.scheduledTimestamp != null &&
                it.scheduledTimestamp <= now
        }
    }

    val stalePendingCount = remember(dayCustomers) {
        val now = System.currentTimeMillis()
        dayCustomers.count {
            (it.status == CustomerStatus.WAITING_LOCATION || it.status == CustomerStatus.MEETING) &&
                (now - it.updatedAt) >= 30 * 60_000L
        }
    }

    val remainingInAreaCount = remember(dayCustomers, activeAreaName) {
        if (activeAreaName.isBlank()) 0
        else dayCustomers.count {
            it.areaName == activeAreaName && (it.areaCallCount == 0 || it.attemptsCount <= 1)
        }
    }

    val currentTabCustomers = remember(
        dayCustomers,
        attemptCustomers,
        selectedSection,
        selectedAttemptSubTab,
        activeAreaName,
        selectedAreaCallSubTab,
        urgentOnlyFilter,
        searchQuery,
        focusedCustomerId
    ) {
        val baseList = when (selectedSection) {
            MainSection.ALL -> dayCustomers
            MainSection.AREAS -> {
                if (selectedAreaCallSubTab == -1) {
                    dayCustomers.filter { it.areaName == activeAreaName }
                } else {
                    dayCustomers.filter {
                        it.areaName == activeAreaName && it.areaCallCount == selectedAreaCallSubTab
                    }
                }
            }
            MainSection.ATTEMPTS -> {
                if (selectedAttemptSubTab == -1) {
                    attemptCustomers
                } else {
                    attemptCustomers.filter { it.attemptsCount == selectedAttemptSubTab }
                }
            }
            MainSection.SCHEDULED -> dayCustomers.filter { it.status == CustomerStatus.SCHEDULED_PICKUP }
            MainSection.WAITING_LOCATION -> dayCustomers.filter { it.status == CustomerStatus.WAITING_LOCATION }
            MainSection.MEETING -> dayCustomers.filter { it.status == CustomerStatus.MEETING }
            MainSection.VERBAL_CANCEL -> dayCustomers.filter { it.status == CustomerStatus.VERBAL_CANCEL }
            MainSection.COMPLETED -> dayCustomers.filter { it.status == CustomerStatus.COMPLETED_3X }
            MainSection.DELIVERED -> dayCustomers.filter { it.status == CustomerStatus.DELIVERED }
        }

        val q = searchQuery.trim()
        baseList
            .asSequence()
            .filter { !urgentOnlyFilter || it.isUrgent }
            .filter { item ->
                val qMatch = q.isEmpty() ||
                    item.phoneNumber.contains(q) ||
                    item.contactName.contains(q, ignoreCase = true) ||
                    item.quickNote.contains(q, ignoreCase = true) ||
                    item.areaName.contains(q, ignoreCase = true) ||
                    item.meetingPlace.contains(q, ignoreCase = true) ||
                    item.scheduledLabel.contains(q, ignoreCase = true) ||
                    item.orderNumber.contains(q, ignoreCase = true) ||
                    item.last4Digits.contains(q, ignoreCase = true) ||
                    item.orderSource.contains(q, ignoreCase = true) ||
                    item.dispositionReason.contains(q, ignoreCase = true) ||
                    (q.contains("مستعجل") && item.isUrgent) ||
                    (q.contains("متكرر") && item.deliveryCount > 1) ||
                    (q.contains("مدفوع") && item.isPaid)
                val fMatch = focusedCustomerId == null || item.id == focusedCustomerId || selectedSection != MainSection.ATTEMPTS
                qMatch && fMatch
            }
            .sortedWith(
                compareByDescending<CustomerEntity> { it.isUrgent }
                    .thenByDescending { it.updatedAt }
            )
            .toList()
    }

    LaunchedEffect(sequentialActive, sequentialIndex, baselineTimestamp, dayCustomers) {
        if (!sequentialActive) return@LaunchedEffect
        val currentId = sequentialQueueIds.getOrNull(sequentialIndex) ?: run {
            sequentialActive = false
            return@LaunchedEffect
        }
        val currentObj = dayCustomers.find { it.id == currentId }
        if (currentObj != null && currentObj.updatedAt > baselineTimestamp) {
            delay(1800L)
            val nextIdx = sequentialIndex + 1
            val nextId = sequentialQueueIds.getOrNull(nextIdx)
            val nextObj = dayCustomers.find { it.id == nextId }
            if (nextObj != null) {
                sequentialIndex = nextIdx
                baselineTimestamp = System.currentTimeMillis()
                dialNumber(context, nextObj.phoneNumber)
            } else {
                sequentialActive = false
                Toast.makeText(context, "انتهت قائمة الاتصال المتتابع", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "RoutePulse (${dayCustomers.size})",
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
                    TextButton(onClick = { refreshContactsAndCache() }) { Text("تحديث") }
                    TextButton(onClick = { showAddBulkDialog = true }) { Text("+ أرقام") }
                    TextButton(onClick = { showSummaryDialog = true }) { Text("ملخص") }
                    TextButton(onClick = { showSettingsDialog = true }) { Text("الإعدادات") }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            val dayTabs = listOf(todayKey, DAY_MODE_ALL) + previousDays
            ScrollableTabRow(
                selectedTabIndex = dayTabs.indexOf(selectedDayKey).coerceAtLeast(0)
            ) {
                dayTabs.forEach { key ->
                    val label = when (key) {
                        todayKey -> "اليوم ($key)"
                        DAY_MODE_ALL -> "كل الأيام"
                        else -> "سجل $key"
                    }
                    Tab(
                        selected = selectedDayKey == key,
                        onClick = {
                            selectedDayKey = key
                            sequentialActive = false
                        },
                        text = { Text(label) }
                    )
                }
            }

            // شريط يوم سابق نحيف ومضغوط لا يأخذ مساحة كبيرة
            if (selectedDayKey != todayKey && selectedDayKey != DAY_MODE_ALL) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "سجل يوم: $selectedDayKey",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF38BDF8)
                    )
                    TextButton(
                        onClick = { selectedDayKey = todayKey },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text("العودة لليوم", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            if (dueScheduledCount > 0 || stalePendingCount > 0 || (selectedSection == MainSection.AREAS && remainingInAreaCount > 0)) {
                val alertParts = buildList {
                    if (dueScheduledCount > 0) add("🔔 حان وقت $dueScheduledCount موعد محدد")
                    if (stalePendingCount > 0) add("⏰ $stalePendingCount معلق (موقع/مقابلة)")
                    if (selectedSection == MainSection.AREAS && remainingInAreaCount > 0) {
                        add("📍 متبقي في $activeAreaName: $remainingInAreaCount")
                    }
                }
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF78350F))
                ) {
                    Text(
                        text = alertParts.joinToString("  |  "),
                        color = Color(0xFFFEF3C7),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            if (sequentialActive) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF0D47A1))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "اتصال متتابع: ${sequentialIndex + 1} من ${sequentialQueueIds.size}",
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = {
                                    val nextIdx = sequentialIndex + 1
                                    val nextId = sequentialQueueIds.getOrNull(nextIdx)
                                    val nextObj = dayCustomers.find { it.id == nextId }
                                    if (nextObj != null) {
                                        sequentialIndex = nextIdx
                                        baselineTimestamp = System.currentTimeMillis()
                                        dialNumber(context, nextObj.phoneNumber)
                                    } else {
                                        sequentialActive = false
                                    }
                                }
                            ) {
                                Text("تخطي")
                            }
                            Button(
                                onClick = { sequentialActive = false },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))
                            ) {
                                Text("إيقاف")
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                placeholder = { Text("بحث بالرقم، الاسم، المنطقة، التتبع، أو متكرر...") },
                singleLine = true
            )

            ScrollableTabRow(
                selectedTabIndex = MainSection.entries.indexOf(selectedSection)
            ) {
                MainSection.entries.forEach { section ->
                    val count = when (section) {
                        MainSection.ALL -> dayCustomers.size
                        MainSection.AREAS -> dayCustomers.count { it.areaName.isNotBlank() }
                        MainSection.ATTEMPTS -> attemptCustomers.size
                        MainSection.SCHEDULED -> dayCustomers.count { it.status == CustomerStatus.SCHEDULED_PICKUP }
                        MainSection.WAITING_LOCATION -> dayCustomers.count { it.status == CustomerStatus.WAITING_LOCATION }
                        MainSection.MEETING -> dayCustomers.count { it.status == CustomerStatus.MEETING }
                        MainSection.VERBAL_CANCEL -> dayCustomers.count { it.status == CustomerStatus.VERBAL_CANCEL }
                        MainSection.COMPLETED -> dayCustomers.count { it.status == CustomerStatus.COMPLETED_3X }
                        MainSection.DELIVERED -> dayCustomers.count { it.status == CustomerStatus.DELIVERED }
                    }
                    Tab(
                        selected = selectedSection == section,
                        onClick = { selectedSection = section },
                        text = { Text("${section.title} ($count)") }
                    )
                }
            }

            if (selectedSection == MainSection.AREAS) {
                if (settings.areas.isEmpty()) {
                    Text(
                        text = "لا توجد مناطق مضافة. أضف مناطقك من الإعدادات.",
                        modifier = Modifier.padding(12.dp)
                    )
                } else {
                    ScrollableTabRow(
                        selectedTabIndex = selectedAreaIndex.coerceIn(0, settings.areas.size - 1)
                    ) {
                        settings.areas.forEachIndexed { idx, area ->
                            val areaTotal = dayCustomers.count { it.areaName == area }
                            Tab(
                                selected = selectedAreaIndex == idx,
                                onClick = {
                                    selectedAreaIndex = idx
                                    selectedAreaCallSubTab = -1
                                },
                                text = { Text("$area ($areaTotal)") }
                            )
                        }
                    }

                    val areaSubOptions = listOf(
                        -1 to "الكل",
                        0 to "لم يُتصل به",
                        1 to "تم الاتصال 1",
                        2 to "تم الاتصال 2",
                        3 to "تم الاتصال 3"
                    )
                    val selectedAreaSubIdx = areaSubOptions.indexOfFirst { it.first == selectedAreaCallSubTab }.coerceAtLeast(0)
                    ScrollableTabRow(selectedTabIndex = selectedAreaSubIdx) {
                        areaSubOptions.forEach { (callCode, label) ->
                            val subCount = if (callCode == -1) {
                                dayCustomers.count { it.areaName == activeAreaName }
                            } else {
                                dayCustomers.count { it.areaName == activeAreaName && it.areaCallCount == callCode }
                            }
                            Tab(
                                selected = selectedAreaCallSubTab == callCode,
                                onClick = { selectedAreaCallSubTab = callCode },
                                text = { Text("$label ($subCount)") }
                            )
                        }
                    }
                }
            }

            if (selectedSection == MainSection.ATTEMPTS) {
                val maxAtt = settings.maxAttempts
                val attemptTabCodes = listOf(-1) + (0..maxAtt).toList()
                val selectedAttemptIdx = attemptTabCodes.indexOf(selectedAttemptSubTab).coerceAtLeast(0)
                ScrollableTabRow(selectedTabIndex = selectedAttemptIdx) {
                    attemptTabCodes.forEach { code ->
                        val subCount = if (code == -1) {
                            attemptCustomers.size
                        } else {
                            attemptCustomers.count { it.attemptsCount == code }
                        }
                        val title = when (code) {
                            -1 -> "الكل"
                            0 -> "جديد (0)"
                            else -> "محاولة $code"
                        }
                        Tab(
                            selected = selectedAttemptSubTab == code,
                            onClick = { selectedAttemptSubTab = code },
                            text = { Text("$title ($subCount)") }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "العدد: ${currentTabCustomers.size}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold
                    )
                    FilterChip(
                        selected = urgentOnlyFilter,
                        onClick = { urgentOnlyFilter = !urgentOnlyFilter },
                        label = { Text("مستعجل ⭐") }
                    )
                }

                Button(
                    onClick = {
                        val queue = currentTabCustomers.map { it.id }
                        if (queue.isNotEmpty()) {
                            sequentialQueueIds = queue
                            sequentialIndex = 0
                            sequentialActive = true
                            baselineTimestamp = System.currentTimeMillis()
                            currentTabCustomers.firstOrNull()?.let {
                                dialNumber(context, it.phoneNumber)
                            }
                        } else {
                            Toast.makeText(context, "لا يوجد أرقام في هذه القائمة", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("اتصال متتابع ▶")
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(currentTabCustomers, key = { it.id }) { customer ->
                    val phoneKey = customer.phoneNumber.takeLast(9).ifBlank { customer.phoneNumber }
                    val dayShipmentCount = shipmentsPerPhoneInDay[phoneKey] ?: 1

                    CustomerItemCard(
                        customer = customer,
                        maxAttempts = settings.maxAttempts,
                        dayShipmentCount = dayShipmentCount,
                        isPreviousDay = customer.dayKey != todayKey,
                        onPromoteToToday = {
                            scope.launch {
                                val promoted = customer.copy(
                                    dayKey = todayKey,
                                    attemptsCount = 0,
                                    areaCallCount = 0,
                                    status = CustomerStatus.PENDING_RETRY,
                                    nextRetryTimestamp = null,
                                    updatedAt = System.currentTimeMillis()
                                )
                                dao.update(promoted)
                                AppDatabase.fastMemoryCache[promoted.phoneNumber] = promoted
                                selectedDayKey = todayKey
                                Toast.makeText(context, "تم ترحيل الرقم لليوم وبدء العداد", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onSaveContact = { savePhoneToContacts(customer) },
                        onEditCard = { editTarget = customer },
                        onResetCard = { resetCardTarget = customer },
                        onCopyPhone = { copyText("رقم الجوال", customer.phoneNumber) },
                        onCopyTracking = { copyText("رقم التتبع", customer.orderNumber) },
                        onCopyCombined = {
                            val line = listOfNotNull(
                                customer.phoneNumber.takeIf { it.isNotBlank() },
                                customer.contactName.takeIf { it.isNotBlank() },
                                customer.areaName.takeIf { it.isNotBlank() }?.let { "منطقة: $it" },
                                customer.orderNumber.takeIf { it.isNotBlank() }?.let { "تتبع: $it" },
                                customer.orderPrice.takeIf { it.isNotBlank() }?.let { "سعر: $it" },
                                customer.last4Digits.takeIf { it.isNotBlank() }?.let { "آخر 4: $it" },
                                if (customer.isPaid) "مدفوع" else null,
                                customer.quickNote.takeIf { it.isNotBlank() }
                            ).joinToString(" | ")
                            copyText("السطر الكامل", line)
                        },
                        onCall = {
                            if (selectedSection == MainSection.AREAS && customer.areaName.isNotBlank()) {
                                val nextAreaCount = (customer.areaCallCount + 1).coerceAtMost(3)
                                scope.launch {
                                    val updated = customer.copy(
                                        areaCallCount = nextAreaCount,
                                        lastCallTimestamp = System.currentTimeMillis(),
                                        updatedAt = System.currentTimeMillis()
                                    )
                                    dao.update(updated)
                                    AppDatabase.fastMemoryCache[updated.phoneNumber] = updated
                                }
                            }
                            dialNumber(context, customer.phoneNumber)
                        },
                        onWhatsAppClick = { whatsappTarget = customer },
                        onToggleUrgent = {
                            scope.launch {
                                val updated = customer.copy(
                                    isUrgent = !customer.isUrgent,
                                    updatedAt = System.currentTimeMillis()
                                )
                                dao.update(updated)
                                AppDatabase.fastMemoryCache[updated.phoneNumber] = updated
                            }
                        },
                        onAreaClick = { areaAssignTarget = customer },
                        onMeetingClick = { meetingTarget = customer },
                        onScheduleClick = { scheduleTarget = customer },
                        onNoteClick = { noteTarget = customer },
                        onOrderDetailsClick = { orderDetailsTarget = customer },
                        onVerbalCancel = {
                            scope.launch {
                                val updated = customer.copy(
                                    status = CustomerStatus.VERBAL_CANCEL,
                                    quickNote = "كنسل شفهياً",
                                    nextRetryTimestamp = null,
                                    updatedAt = System.currentTimeMillis()
                                )
                                dao.update(updated)
                                AppDatabase.fastMemoryCache[updated.phoneNumber] = updated
                            }
                        },
                        onWaitingLocation = {
                            val now = System.currentTimeMillis()
                            scope.launch {
                                val updated = customer.copy(
                                    status = CustomerStatus.WAITING_LOCATION,
                                    hasSavedLocation = true,
                                    quickNote = if (customer.quickNote.isBlank()) "بيرسل الموقع" else customer.quickNote,
                                    locationPromisedAt = now,
                                    nextRetryTimestamp = null,
                                    updatedAt = now
                                )
                                dao.update(updated)
                                AppDatabase.fastMemoryCache[updated.phoneNumber] = updated
                            }
                        },
                        onDelivered = {
                            scope.launch {
                                val updated = customer.copy(
                                    status = CustomerStatus.DELIVERED,
                                    deliveryCount = customer.deliveryCount + 1,
                                    hasSavedLocation = true,
                                    nextRetryTimestamp = null,
                                    updatedAt = System.currentTimeMillis()
                                )
                                dao.update(updated)
                                AppDatabase.fastMemoryCache[updated.phoneNumber] = updated
                            }
                        }
                    )
                }
            }
        }
    }

    // نافذة تفاصيل الطلبية القابلة للتوسيع باللون الأحمر (رقم الطلبية، السعر، آخر 4 أرقام، مدفوع، المصدر)
    orderDetailsTarget?.let { target ->
        var expanded by remember(target.id) { mutableStateOf(true) }
        var orderNum by remember(target.id) { mutableStateOf(target.orderNumber) }
        var orderPrice by remember(target.id) { mutableStateOf(target.orderPrice) }
        var last4 by remember(target.id) { mutableStateOf(target.last4Digits) }
        var paidState by remember(target.id) { mutableStateOf(target.isPaid) }
        var orderSource by remember(target.id) { mutableStateOf(target.orderSource) }
        val sources = listOf("شي إن", "تيمو", "متاجر أخرى")

        AlertDialog(
            onDismissRequest = { orderDetailsTarget = null },
            containerColor = Color(0xFF450A0A),
            title = {
                Text(
                    "تفاصيل الطلبية: ${target.phoneNumber}",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (expanded) "▲ طي الحقول" else "▼ توسيع الحقول",
                            color = Color.White
                        )
                    }

                    if (expanded) {
                        OutlinedTextField(
                            value = orderNum,
                            onValueChange = { orderNum = it },
                            label = { Text("رقم الطلبية / التتبع", color = Color(0xFFFECACA)) },
                            singleLine = true
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = orderPrice,
                                onValueChange = { orderPrice = it },
                                modifier = Modifier.weight(1f),
                                label = { Text("السعر", color = Color(0xFFFECACA)) },
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = last4,
                                onValueChange = { last4 = it.filter { ch -> ch.isDigit() }.take(4) },
                                modifier = Modifier.weight(1f),
                                label = { Text("آخر 4 أرقام", color = Color(0xFFFECACA)) },
                                singleLine = true
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = paidState, onCheckedChange = { paidState = it })
                            Text("مدفوع", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                        Text("مصدر الطلب:", color = Color.White, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            sources.forEach { src ->
                                FilterChip(
                                    selected = orderSource == src,
                                    onClick = { orderSource = if (orderSource == src) "" else src },
                                    label = { Text(src) }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            val updated = target.copy(
                                orderNumber = orderNum.trim(),
                                orderPrice = orderPrice.trim(),
                                last4Digits = last4.trim(),
                                isPaid = paidState,
                                orderSource = orderSource.trim(),
                                updatedAt = System.currentTimeMillis()
                            )
                            dao.update(updated)
                            AppDatabase.fastMemoryCache[updated.phoneNumber] = updated
                        }
                        orderDetailsTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                ) {
                    Text("حفظ", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { orderDetailsTarget = null }) {
                    Text("إغلاق", color = Color.White)
                }
            }
        )
    }

    // نافذة "موعد محدد" / مستودع أو نقطة تسليم
    scheduleTarget?.let { target ->
        var customSlotText by remember(target.id) { mutableStateOf(target.scheduledLabel) }
        val presets = listOf(
            "العصر (4:00 م)" to 16 * 60,
            "المغرب (6:00 م)" to 18 * 60,
            "بعد ساعتين" to -2,
            "استلام من المستودع" to 0,
            "نقطة تسليم" to 0
        )

        AlertDialog(
            onDismissRequest = { scheduleTarget = null },
            title = { Text("موعد محدد / نقطة تسليم: ${target.phoneNumber}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    presets.forEach { (label, code) ->
                        OutlinedButton(
                            onClick = {
                                val now = System.currentTimeMillis()
                                val targetTime = when (code) {
                                    -2 -> now + 2 * 3_600_000L
                                    0 -> now
                                    else -> {
                                        val cal = Calendar.getInstance().apply {
                                            set(Calendar.HOUR_OF_DAY, code / 60)
                                            set(Calendar.MINUTE, code % 60)
                                            set(Calendar.SECOND, 0)
                                        }
                                        cal.timeInMillis
                                    }
                                }
                                scope.launch {
                                    val updated = target.copy(
                                        status = CustomerStatus.SCHEDULED_PICKUP,
                                        scheduledLabel = label,
                                        scheduledTimestamp = targetTime,
                                        quickNote = label,
                                        nextRetryTimestamp = null,
                                        updatedAt = now
                                    )
                                    dao.update(updated)
                                    AppDatabase.fastMemoryCache[updated.phoneNumber] = updated
                                }
                                scheduleTarget = null
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(label)
                        }
                    }

                    OutlinedTextField(
                        value = customSlotText,
                        onValueChange = { customSlotText = it },
                        label = { Text("أو اكتب وقتاً / نقطة تسليم مخصصة") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val label = customSlotText.trim().ifBlank { "موعد محدد" }
                    val now = System.currentTimeMillis()
                    scope.launch {
                        val updated = target.copy(
                            status = CustomerStatus.SCHEDULED_PICKUP,
                            scheduledLabel = label,
                            scheduledTimestamp = now + 60 * 60_000L,
                            quickNote = label,
                            nextRetryTimestamp = null,
                            updatedAt = now
                        )
                        dao.update(updated)
                        AppDatabase.fastMemoryCache[updated.phoneNumber] = updated
                    }
                    scheduleTarget = null
                }) {
                    Text("حفظ الموعد")
                }
            },
            dismissButton = {
                TextButton(onClick = { scheduleTarget = null }) { Text("إلغاء") }
            }
        )
    }

    // نافذة تعديل البطاقة بشكل مباشر وشامل
    editTarget?.let { target ->
        var phoneEdit by remember(target.id) { mutableStateOf(target.phoneNumber) }
        var nameEdit by remember(target.id) { mutableStateOf(target.contactName) }
        var areaEdit by remember(target.id) { mutableStateOf(target.areaName) }
        var noteEdit by remember(target.id) { mutableStateOf(target.quickNote) }
        var orderEdit by remember(target.id) { mutableStateOf(target.orderNumber) }
        var priceEdit by remember(target.id) { mutableStateOf(target.orderPrice) }
        var last4Edit by remember(target.id) { mutableStateOf(target.last4Digits) }
        var paidEdit by remember(target.id) { mutableStateOf(target.isPaid) }

        AlertDialog(
            onDismissRequest = { editTarget = null },
            title = { Text("تعديل بيانات البطاقة") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(value = phoneEdit, onValueChange = { phoneEdit = it }, label = { Text("الرقم") }, singleLine = true)
                    OutlinedTextField(value = nameEdit, onValueChange = { nameEdit = it }, label = { Text("الاسم") }, singleLine = true)
                    OutlinedTextField(value = areaEdit, onValueChange = { areaEdit = it }, label = { Text("المنطقة") }, singleLine = true)
                    OutlinedTextField(value = orderEdit, onValueChange = { orderEdit = it }, label = { Text("رقم الطلبية / التتبع") }, singleLine = true)
                    OutlinedTextField(value = priceEdit, onValueChange = { priceEdit = it }, label = { Text("السعر") }, singleLine = true)
                    OutlinedTextField(value = last4Edit, onValueChange = { last4Edit = it }, label = { Text("آخر 4 أرقام") }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = paidEdit, onCheckedChange = { paidEdit = it })
                        Text("مدفوع")
                    }
                    OutlinedTextField(value = noteEdit, onValueChange = { noteEdit = it }, label = { Text("الملاحظة") })
                }
            },
            confirmButton = {
                Button(onClick = {
                    val normPhone = AppDatabase.normalizePhone(phoneEdit).ifBlank { target.phoneNumber }
                    scope.launch {
                        val updated = target.copy(
                            phoneNumber = normPhone,
                            contactName = nameEdit.trim(),
                            areaName = areaEdit.trim(),
                            orderNumber = orderEdit.trim(),
                            orderPrice = priceEdit.trim(),
                            last4Digits = last4Edit.trim(),
                            isPaid = paidEdit,
                            quickNote = noteEdit.trim(),
                            updatedAt = System.currentTimeMillis()
                        )
                        dao.update(updated)
                        AppDatabase.fastMemoryCache[updated.phoneNumber] = updated
                    }
                    editTarget = null
                }) {
                    Text("حفظ التعديل")
                }
            },
            dismissButton = {
                TextButton(onClick = { editTarget = null }) { Text("إلغاء") }
            }
        )
    }

    // نافذة إعادة تهيئة البطاقة (مسح الملاحظات والموقع والتفاصيل وإعادتها لحالة جديدة)
    resetCardTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { resetCardTarget = null },
            title = { Text("إعادة تهيئة البطاقة") },
            text = { Text("هل تريد مسح الملاحظات والموقع المحفوظ وتفاصيل الطلبية للرقم ${target.phoneNumber} وإعادته كبطاقة جديدة؟") },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            val resetObj = target.copy(
                                attemptsCount = 0,
                                areaCallCount = 0,
                                status = CustomerStatus.PENDING_RETRY,
                                isUrgent = false,
                                meetingPlace = "",
                                scheduledLabel = "",
                                scheduledTimestamp = null,
                                dispositionReason = "",
                                quickNote = "",
                                orderNumber = "",
                                orderPrice = "",
                                last4Digits = "",
                                isPaid = false,
                                orderSource = "",
                                hasSavedLocation = false,
                                nextRetryTimestamp = null,
                                updatedAt = System.currentTimeMillis()
                            )
                            dao.update(resetObj)
                            AppDatabase.fastMemoryCache[resetObj.phoneNumber] = resetObj
                        }
                        resetCardTarget = null
                        Toast.makeText(context, "تمت إعادة تهيئة البطاقة", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))
                ) {
                    Text("إعادة تهيئة", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { resetCardTarget = null }) { Text("إلغاء") }
            }
        )
    }

    if (showAddBulkDialog) {
        var rawText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddBulkDialog = false },
            title = { Text("إضافة أرقام دفعة واحدة") },
            text = {
                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                    placeholder = { Text("الصق أرقام العملاء هنا...") }
                )
            },
            confirmButton = {
                Button(onClick = {
                    val tokens = rawText.split(Regex("[^+0-9]+"))
                        .map { AppDatabase.normalizePhone(it.trim()) }
                        .filter { it.length >= 7 }

                    scope.launch {
                        val contactsMap: Map<String, String> = withContext(Dispatchers.IO) {
                            loadPhoneContactsMap(context)
                        }
                        val allRows = dao.getAllOnce()
                        val todayRowsByTail = allRows
                            .filter { it.dayKey == todayKey }
                            .groupBy { it.phoneNumber.takeLast(9) }

                        tokens.forEach { num ->
                            val tail = num.takeLast(9)
                            val matchedName: String = contactsMap[num] ?: contactsMap[tail] ?: ""
                            val prevHistory = allRows.firstOrNull { it.phoneNumber.takeLast(9) == tail }
                            val existingCount = todayRowsByTail[tail]?.size ?: 0
                            val multiNote = if (existingCount >= 1) {
                                "لهذا العميل ${existingCount + 1} شحنات اليوم"
                            } else {
                                "جاهز للاتصال"
                            }

                            val entity = CustomerEntity(
                                phoneNumber = num,
                                contactName = matchedName.ifBlank { prevHistory?.contactName.orEmpty() },
                                dayKey = todayKey,
                                attemptsCount = 0,
                                maxAttempts = settings.maxAttempts,
                                status = CustomerStatus.PENDING_RETRY,
                                areaName = prevHistory?.areaName.orEmpty(),
                                deliveryCount = prevHistory?.deliveryCount ?: 0,
                                hasSavedLocation = prevHistory?.hasSavedLocation ?: false,
                                quickNote = multiNote
                            )
                            val id = dao.insert(entity)
                            AppDatabase.fastMemoryCache[num] = entity.copy(id = id)
                        }
                        Toast.makeText(context, "تمت إضافة ${tokens.size} رقم", Toast.LENGTH_SHORT).show()
                    }
                    showAddBulkDialog = false
                }) {
                    Text("إضافة")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddBulkDialog = false }) { Text("إلغاء") }
            }
        )
    }

    areaAssignTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { areaAssignTarget = null },
            title = { Text("تعيين منطقة: ${target.phoneNumber}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    settings.areas.forEach { area ->
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val updated = target.copy(
                                        areaName = area,
                                        areaCallCount = 0,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                    dao.update(updated)
                                    AppDatabase.fastMemoryCache[updated.phoneNumber] = updated
                                }
                                areaAssignTarget = null
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (target.areaName == area) "✓ $area" else area)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { areaAssignTarget = null }) { Text("إغلاق") }
            }
        )
    }

    meetingTarget?.let { target ->
        var place by remember(target.id) { mutableStateOf(target.meetingPlace) }
        var newPlaceText by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { meetingTarget = null },
            title = { Text("مقابلة: ${target.phoneNumber}") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    settings.meetingPlaces.forEach { p ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = place == p,
                                onClick = { place = p },
                                label = { Text(p) }
                            )
                            TextButton(onClick = {
                                settings.updateMeetingPlaces(settings.meetingPlaces - p)
                            }) {
                                Text("حذف", color = Color(0xFFEF4444))
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = newPlaceText,
                            onValueChange = { newPlaceText = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("أضف مكاناً جديداً...") },
                            singleLine = true
                        )
                        Button(onClick = {
                            if (newPlaceText.isNotBlank()) {
                                settings.updateMeetingPlaces(settings.meetingPlaces + newPlaceText.trim())
                                place = newPlaceText.trim()
                                newPlaceText = ""
                            }
                        }) {
                            Text("+")
                        }
                    }

                    OutlinedTextField(
                        value = place,
                        onValueChange = { place = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("اكتب مكان المقابلة...") }
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val finalPlace = place.trim().ifBlank { "مكان متفق عليه" }
                    scope.launch {
                        val updated = target.copy(
                            status = CustomerStatus.MEETING,
                            meetingPlace = finalPlace,
                            quickNote = "يقابلني: $finalPlace",
                            nextRetryTimestamp = null,
                            updatedAt = System.currentTimeMillis()
                        )
                        dao.update(updated)
                        AppDatabase.fastMemoryCache[updated.phoneNumber] = updated
                    }
                    meetingTarget = null
                }) {
                    Text("حفظ في مقابلة")
                }
            },
            dismissButton = {
                TextButton(onClick = { meetingTarget = null }) { Text("إلغاء") }
            }
        )
    }

    noteTarget?.let { target ->
        var note by remember(target.id) { mutableStateOf(target.quickNote) }
        var reason by remember(target.id) { mutableStateOf(target.dispositionReason) }

        AlertDialog(
            onDismissRequest = { noteTarget = null },
            title = { Text("ملاحظة وحالة: ${target.phoneNumber}") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("سبب عدم الرد:", fontWeight = FontWeight.Bold)
                    settings.dispositionReasons.chunked(2).forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            rowItems.forEach { r ->
                                FilterChip(
                                    selected = reason == r,
                                    onClick = { reason = if (reason == r) "" else r },
                                    label = { Text(r) }
                                )
                            }
                        }
                    }

                    Text("اختصارات سريعة:", fontWeight = FontWeight.Bold)
                    settings.quickNotePresets.chunked(2).forEach { rowPresets ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            rowPresets.forEach { preset ->
                                OutlinedButton(onClick = {
                                    note = if (note.isBlank()) preset else "$note | $preset"
                                }) {
                                    Text(preset)
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                        placeholder = { Text("اكتب ملاحظتك الكاملة هنا...") }
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val computedStatus = when {
                        note.contains("كنسل") -> CustomerStatus.VERBAL_CANCEL
                        note.contains("الموقع") || note.contains("موقع") -> CustomerStatus.WAITING_LOCATION
                        else -> target.status
                    }
                    scope.launch {
                        val updated = target.copy(
                            dispositionReason = reason,
                            quickNote = note.trim(),
                            status = computedStatus,
                            nextRetryTimestamp = if (computedStatus == CustomerStatus.PENDING_RETRY) target.nextRetryTimestamp else null,
                            updatedAt = System.currentTimeMillis()
                        )
                        dao.update(updated)
                        AppDatabase.fastMemoryCache[updated.phoneNumber] = updated
                    }
                    noteTarget = null
                }) {
                    Text("حفظ")
                }
            },
            dismissButton = {
                TextButton(onClick = { noteTarget = null }) { Text("إغلاق") }
            }
        )
    }

    whatsappTarget?.let { target ->
        val activeScenarios = settings.scenarios.filter { it.message.isNotBlank() }
        AlertDialog(
            onDismissRequest = { whatsappTarget = null },
            title = { Text("إرسال واتساب إلى ${target.phoneNumber}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (activeScenarios.isEmpty()) {
                        Text("لم تقم بإعداد نص سيناريو بعد. افتح الإعدادات لتجهيز سيناريوهاتك.")
                    } else {
                        activeScenarios.forEach { sc ->
                            OutlinedButton(
                                onClick = {
                                    openWhatsApp(context, target.phoneNumber, sc.message)
                                    whatsappTarget = null
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("${sc.slot}. ${sc.label.ifBlank { "سيناريو ${sc.slot}" }}")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { whatsappTarget = null }) { Text("إغلاق") }
            }
        )
    }

    if (showSummaryDialog) {
        val summaryText = buildString {
            appendLine("ملخص ($selectedDayKey):")
            appendLine("إجمالي العملاء: ${dayCustomers.size}")
            appendLine("عملاء متكررون: ${dayCustomers.count { it.deliveryCount > 1 }}")
            appendLine("موعد محدد: ${dayCustomers.count { it.status == CustomerStatus.SCHEDULED_PICKUP }}")
            appendLine("تم التسليم: ${dayCustomers.count { it.status == CustomerStatus.DELIVERED }}")
            appendLine("بانتظار الموقع: ${dayCustomers.count { it.status == CustomerStatus.WAITING_LOCATION }}")
            appendLine("مقابلة: ${dayCustomers.count { it.status == CustomerStatus.MEETING }}")
            appendLine("كنسل شفهياً: ${dayCustomers.count { it.status == CustomerStatus.VERBAL_CANCEL }}")
            appendLine("مكتمل المحاولات: ${dayCustomers.count { it.status == CustomerStatus.COMPLETED_3X }}")
        }
        AlertDialog(
            onDismissRequest = { showSummaryDialog = false },
            title = { Text("ملخص السجل") },
            text = { Text(summaryText) },
            confirmButton = {
                Button(onClick = {
                    copyText("ملخص السجل", summaryText)
                    showSummaryDialog = false
                }) {
                    Text("نسخ الملخص")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showSummaryDialog = false
                    showConfirmResetDialog = true
                }) {
                    Text("تصفير السجل", color = Color(0xFFEF4444))
                }
            }
        )
    }

    if (showConfirmResetDialog) {
        var confirmInput by remember { mutableStateOf("") }
        val isYesTyped = confirmInput.trim() == "Yes"

        AlertDialog(
            onDismissRequest = { showConfirmResetDialog = false },
            title = { Text("تأكيد مسح جميع السجل") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("تحذير: سيتم مسح جميع الأرقام والسجل التاريخي نهائياً. اكتب كلمة Yes بالضبط لتفعيل زر التصفير:")
                    OutlinedTextField(
                        value = confirmInput,
                        onValueChange = { confirmInput = it },
                        placeholder = { Text("اكتب Yes هنا") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = isYesTyped,
                    onClick = {
                        scope.launch {
                            dao.clearAll()
                            AppDatabase.fastMemoryCache.clear()
                        }
                        showConfirmResetDialog = false
                        Toast.makeText(context, "تم مسح السجل", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))
                ) {
                    Text("تأكيد التصفير")
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmResetDialog = false }) { Text("إلغاء") }
            }
        )
    }

    if (showSettingsDialog) {
        var attemptsInput by remember { mutableStateOf(settings.maxAttempts.toString()) }
        var delayMinutesInput by remember { mutableStateOf(settings.retryDelayMinutes.toString()) }
        var ringSecInput by remember { mutableStateOf(settings.ringAlertSeconds.toString()) }
        var autoCloseSecInput by remember { mutableStateOf(settings.overlayAutoCloseSeconds.toString()) }
        var themeChoice by remember { mutableStateOf(settings.themeMode) }
        var overlayChoice by remember { mutableStateOf(settings.floatingOverlayEnabled) }
        var overlaySizeChoice by remember { mutableStateOf(settings.overlaySizeMode) }
        var unknownLabelInput by remember { mutableStateOf(settings.unknownNumberLabel) }
        var areasInput by remember { mutableStateOf(settings.areas.joinToString("\n")) }
        var meetingPlacesInput by remember { mutableStateOf(settings.meetingPlaces.joinToString("\n")) }
        var presetsInput by remember { mutableStateOf(settings.quickNotePresets.joinToString("\n")) }
        var reasonsInput by remember { mutableStateOf(settings.dispositionReasons.joinToString("\n")) }
        var draftScenarios by remember { mutableStateOf(settings.scenarios) }

        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("الإعدادات والتخصيص الشامل") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("الوضع البصري:", fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ThemeModeOption.entries.forEach { mode ->
                            val label = when (mode) {
                                ThemeModeOption.SYSTEM -> "تلقائي"
                                ThemeModeOption.LIGHT -> "نهاري"
                                ThemeModeOption.DARK -> "ليلي"
                            }
                            FilterChip(
                                selected = themeChoice == mode,
                                onClick = { themeChoice = mode },
                                label = { Text(label) }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = attemptsInput,
                        onValueChange = { attemptsInput = it.filter { ch -> ch.isDigit() } },
                        label = { Text("عدد المحاولات") },
                        singleLine = true
                    )

                    OutlinedTextField(
                        value = delayMinutesInput,
                        onValueChange = { delayMinutesInput = it.filter { ch -> ch.isDigit() } },
                        label = { Text("مدة الانتظار قبل إعادة الاتصال (بالدقائق)") },
                        singleLine = true
                    )

                    OutlinedTextField(
                        value = ringSecInput,
                        onValueChange = { ringSecInput = it.filter { ch -> ch.isDigit() } },
                        label = { Text("مؤقت الرنين قبل التنبيه (بالثواني)") },
                        singleLine = true
                    )

                    OutlinedTextField(
                        value = autoCloseSecInput,
                        onValueChange = { autoCloseSecInput = it.filter { ch -> ch.isDigit() } },
                        label = { Text("إغلاق النافذة العائمة تلقائياً بعد المكالمة (بالثواني - افتراضي 20)") },
                        singleLine = true
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("النافذة العائمة الفورية")
                        Switch(checked = overlayChoice, onCheckedChange = { checked ->
                            overlayChoice = checked
                            if (checked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        })
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = overlaySizeChoice == OverlaySizeMode.LARGE,
                            onClick = { overlaySizeChoice = OverlaySizeMode.LARGE },
                            label = { Text("نافذة كبيرة") }
                        )
                        FilterChip(
                            selected = overlaySizeChoice == OverlaySizeMode.COMPACT,
                            onClick = { overlaySizeChoice = OverlaySizeMode.COMPACT },
                            label = { Text("نافذة مدمجة") }
                        )
                    }

                    OutlinedTextField(
                        value = unknownLabelInput,
                        onValueChange = { unknownLabelInput = it },
                        label = { Text("عبارة الرقم الجديد غير المسجل") }
                    )

                    OutlinedTextField(
                        value = areasInput,
                        onValueChange = { areasInput = it },
                        label = { Text("المناطق اليدوية (كل منطقة في سطر)") }
                    )

                    OutlinedTextField(
                        value = meetingPlacesInput,
                        onValueChange = { meetingPlacesInput = it },
                        label = { Text("أماكن المقابلة السريعة (كل مكان في سطر)") }
                    )

                    OutlinedTextField(
                        value = presetsInput,
                        onValueChange = { presetsInput = it },
                        label = { Text("اختصارات الملاحظات السريعة (كل اختصار في سطر)") }
                    )

                    OutlinedTextField(
                        value = reasonsInput,
                        onValueChange = { reasonsInput = it },
                        label = { Text("أسباب عدم الرد (كل سبب في سطر)") }
                    )

                    Text("سيناريوهات الواتساب (1 إلى 6):", fontWeight = FontWeight.Bold)
                    draftScenarios.forEachIndexed { idx, sc ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedTextField(
                                    value = sc.label,
                                    onValueChange = { newLabel ->
                                        draftScenarios = draftScenarios.toMutableList().apply {
                                            this[idx] = sc.copy(label = newLabel)
                                        }
                                    },
                                    label = { Text("اختصار سيناريو ${sc.slot}") },
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = sc.message,
                                    onValueChange = { newMsg ->
                                        draftScenarios = draftScenarios.toMutableList().apply {
                                            this[idx] = sc.copy(message = newMsg)
                                        }
                                    },
                                    label = { Text("نص رسالة سيناريو ${sc.slot}") }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val parsedAttempts = attemptsInput.toIntOrNull() ?: settings.maxAttempts
                    val parsedDelay = delayMinutesInput.toIntOrNull() ?: settings.retryDelayMinutes
                    val parsedRing = ringSecInput.toIntOrNull() ?: settings.ringAlertSeconds
                    val parsedAutoClose = autoCloseSecInput.toIntOrNull() ?: settings.overlayAutoCloseSeconds

                    settings.updateGeneralSettings(
                        newMaxAttempts = parsedAttempts,
                        newRetryDelayMinutes = parsedDelay,
                        newRingAlertSeconds = parsedRing,
                        newOverlayAutoCloseSeconds = parsedAutoClose,
                        newThemeMode = themeChoice,
                        newOverlayEnabled = overlayChoice,
                        newOverlaySizeMode = overlaySizeChoice,
                        newUnknownLabel = unknownLabelInput
                    )
                    settings.updateAreas(areasInput.lines())
                    settings.updateMeetingPlaces(meetingPlacesInput.lines())
                    settings.updateQuickNotePresets(presetsInput.lines())
                    settings.updateDispositionReasons(reasonsInput.lines())
                    settings.saveScenarios(draftScenarios)
                    selectedAttemptSubTab = -1
                    showSettingsDialog = false
                    Toast.makeText(context, "تم حفظ الإعدادات", Toast.LENGTH_SHORT).show()
                }) {
                    Text("حفظ")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSettingsDialog = false }) { Text("إلغاء") }
            }
        )
    }
}

@Composable
private fun CustomerItemCard(
    customer: CustomerEntity,
    maxAttempts: Int,
    dayShipmentCount: Int,
    isPreviousDay: Boolean,
    onPromoteToToday: () -> Unit,
    onSaveContact: () -> Unit,
    onEditCard: () -> Unit,
    onResetCard: () -> Unit,
    onCopyPhone: () -> Unit,
    onCopyTracking: () -> Unit,
    onCopyCombined: () -> Unit,
    onCall: () -> Unit,
    onWhatsAppClick: () -> Unit,
    onToggleUrgent: () -> Unit,
    onAreaClick: () -> Unit,
    onMeetingClick: () -> Unit,
    onScheduleClick: () -> Unit,
    onNoteClick: () -> Unit,
    onOrderDetailsClick: () -> Unit,
    onVerbalCancel: () -> Unit,
    onWaitingLocation: () -> Unit,
    onDelivered: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val hasImportantOrder = customer.hasImportantOrderDetails()

    val bgColor = if (isDark) {
        when {
            customer.isUrgent -> Color(0xFF4C1D24)
            customer.status == CustomerStatus.MEETING -> Color(0xFF133B3A)
            customer.status == CustomerStatus.SCHEDULED_PICKUP -> Color(0xFF2D2548)
            customer.status == CustomerStatus.VERBAL_CANCEL -> Color(0xFF3F1D24)
            customer.status == CustomerStatus.WAITING_LOCATION -> Color(0xFF3E3117)
            customer.status == CustomerStatus.DELIVERED -> Color(0xFF163826)
            else -> Color(0xFF1E293B)
        }
    } else {
        when {
            customer.isUrgent -> Color(0xFFFFCDD2)
            customer.status == CustomerStatus.MEETING -> Color(0xFFE0F2F1)
            customer.status == CustomerStatus.SCHEDULED_PICKUP -> Color(0xFFEDE9FE)
            customer.status == CustomerStatus.VERBAL_CANCEL -> Color(0xFFFFEBEE)
            customer.status == CustomerStatus.WAITING_LOCATION -> Color(0xFFFFF8E1)
            customer.status == CustomerStatus.DELIVERED -> Color(0xFFE8F5E9)
            else -> Color(0xFFF1F5F9)
        }
    }

    val border = if (customer.isUrgent) BorderStroke(1.5.dp, Color(0xFFDC2626)) else null
    val primaryTextColor = if (isDark) Color(0xFFF8FAFC) else Color(0xFF0F172A)
    val secondaryTextColor = if (isDark) Color(0xFFE2E8F0) else Color(0xFF334155)

    Card(
        modifier = Modifier.fillMaxWidth(),
        border = border,
        colors = CardDefaults.cardColors(containerColor = bgColor)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val nameDisplay = customer.contactName.takeIf { it.isNotBlank() }?.let { " - $it" } ?: ""
                Text(
                    text = if (customer.isUrgent) "⭐ ${customer.phoneNumber}$nameDisplay" else "${customer.phoneNumber}$nameDisplay",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = primaryTextColor
                )
                Text(
                    text = "محاولة ${customer.attemptsCount}/$maxAttempts",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryTextColor
                )
            }

            if (dayShipmentCount > 1 || customer.deliveryCount > 1 || customer.hasSavedLocation) {
                val badges = buildList {
                    if (dayShipmentCount > 1) add("📦 لهذا العميل $dayShipmentCount شحنات اليوم")
                    if (customer.deliveryCount > 1) add("🔁 عميل متكرر (${customer.deliveryCount} مرات)")
                    if (customer.hasSavedLocation) add("📍 الموقع جاهز")
                }
                Text(
                    text = badges.joinToString("  •  "),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isDark) Color(0xFF86EFAC) else Color(0xFF15803D)
                )
            }

            if (hasImportantOrder) {
                val detailsLine = buildList {
                    if (customer.orderNumber.isNotBlank()) add("طلبية/تتبع: ${customer.orderNumber}")
                    if (customer.orderPrice.isNotBlank()) add("سعر: ${customer.orderPrice}")
                    if (customer.last4Digits.isNotBlank()) add("آخر 4: ${customer.last4Digits}")
                    if (customer.isPaid) add("مدفوع ✓")
                    if (customer.orderSource.isNotBlank()) add("مصدر: ${customer.orderSource}")
                }.joinToString(" | ")
                Text(
                    text = "تفاصيل الطلبية: $detailsLine",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isDark) Color(0xFFF87171) else Color(0xFFDC2626)
                )
            }

            if (customer.scheduledLabel.isNotBlank()) {
                Text(
                    text = "موعد محدد: ${customer.scheduledLabel}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isDark) Color(0xFFC4B5FD) else Color(0xFF5B21B6)
                )
            }

            if (customer.areaName.isNotBlank()) {
                Text(
                    text = "المنطقة: ${customer.areaName} (اتصالات المنطقة: ${customer.areaCallCount})",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isDark) Color(0xFF7DD3FC) else Color(0xFF0369A1)
                )
            }

            Text(
                text = "آخر اتصال: ${formatRelativeCallTimeText(customer.lastCallTimestamp)}",
                style = MaterialTheme.typography.bodySmall,
                color = secondaryTextColor
            )

            if (customer.dispositionReason.isNotBlank()) {
                Text(
                    text = "السبب: ${customer.dispositionReason}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = primaryTextColor
                )
            }

            if (customer.meetingPlace.isNotBlank()) {
                Text(
                    text = "مكان المقابلة: ${customer.meetingPlace}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = primaryTextColor
                )
            }

            if (customer.quickNote.isNotBlank()) {
                Text(
                    text = "ملاحظة: ${customer.quickNote}",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryTextColor
                )
            }

            // نسخ سريع + حفظ جهة اتصال + تعديل + إعادة تهيئة
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = onCopyPhone,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text("نسخ الرقم", maxLines = 1, color = primaryTextColor)
                }
                if (customer.orderNumber.isNotBlank()) {
                    OutlinedButton(
                        onClick = onCopyTracking,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                    ) {
                        Text("نسخ التتبع", maxLines = 1, color = primaryTextColor)
                    }
                }
                OutlinedButton(
                    onClick = onCopyCombined,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text("نسخ السطر", maxLines = 1, color = primaryTextColor)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = onSaveContact,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text("حفظ جهة اتصال", maxLines = 1, color = primaryTextColor)
                }
                OutlinedButton(
                    onClick = onEditCard,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text("تعديل", maxLines = 1, color = primaryTextColor)
                }
                OutlinedButton(
                    onClick = onResetCard,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text("إعادة تهيئة", maxLines = 1, color = Color(0xFFEF4444))
                }
            }

            if (isPreviousDay) {
                Button(
                    onClick = onPromoteToToday,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C3AED))
                ) {
                    Text("ترحيل إلى اليوم (بدء عدّاد اليوم مع حفظ التاريخ)", color = Color.White)
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = onOrderDetailsClick,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("تفاصيل الطلبية", maxLines = 1, color = Color(0xFFEF4444), fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onScheduleClick,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("موعد محدد", maxLines = 1, color = primaryTextColor)
                }
                OutlinedButton(
                    onClick = onAreaClick,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("منطقة", maxLines = 1, color = primaryTextColor)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = onToggleUrgent,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text(if (customer.isUrgent) "إلغاء عاجل" else "مستعجل", maxLines = 1, color = primaryTextColor)
                }
                OutlinedButton(
                    onClick = onMeetingClick,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("يقابلني", maxLines = 1, color = primaryTextColor)
                }
                OutlinedButton(
                    onClick = onNoteClick,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("ملاحظة", maxLines = 1, color = primaryTextColor)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = onVerbalCancel,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("كنسل", maxLines = 1, color = primaryTextColor)
                }
                OutlinedButton(
                    onClick = onWaitingLocation,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("بيرسل موقع", maxLines = 1, color = primaryTextColor)
                }
                OutlinedButton(
                    onClick = onDelivered,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("تم التسليم", maxLines = 1, color = primaryTextColor)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = onCall,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1565C0))
                ) {
                    Text("اتصال", color = Color.White)
                }
                Button(
                    onClick = onWhatsAppClick,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                ) {
                    Text("واتساب", color = Color.White)
                }
            }
        }
    }
}

private fun loadPhoneContactsMap(context: Context): Map<String, String> {
    val result = HashMap<String, String>()
    try {
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
        )
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            null
        )?.use { cursor ->
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            while (cursor.moveToNext()) {
                val rawNum = if (numIdx >= 0) cursor.getString(numIdx) else null
                val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                if (!rawNum.isNullOrBlank() && !name.isNullOrBlank()) {
                    val norm = AppDatabase.normalizePhone(rawNum)
                    val cleanName = name.trim()
                    if (norm.isNotBlank() && !result.containsKey(norm)) {
                        result[norm] = cleanName
                    }
                    val tail9 = norm.takeLast(9)
                    if (tail9.length == 9 && !result.containsKey(tail9)) {
                        result[tail9] = cleanName
                    }
                }
            }
        }
    } catch (_: Exception) {
    }
    return result
}

private fun formatRelativeCallTimeText(timestampMs: Long?, nowMs: Long = System.currentTimeMillis()): String {
    if (timestampMs == null || timestampMs <= 0L) return "لم يُتصل به بعد"
    val diffMs = (nowMs - timestampMs).coerceAtLeast(0L)
    val minutes = diffMs / 60_000L
    val hours = diffMs / 3_600_000L
    val days = diffMs / 86_400_000L

    val exactTime = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(timestampMs))
    val relative = when {
        minutes < 1L -> "الآن"
        minutes < 60L -> "قبل $minutes دقيقة"
        hours < 24L -> "قبل $hours ساعة"
        days == 1L -> "قبل يوم"
        days == 2L -> "قبل يومين"
        else -> "قبل $days أيام"
    }
    return "$relative ($exactTime)"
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
