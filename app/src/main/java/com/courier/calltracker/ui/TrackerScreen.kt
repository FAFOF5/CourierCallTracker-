package com.courier.calltracker.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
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
import com.courier.calltracker.data.AppDatabase
import com.courier.calltracker.data.AppSettingsStore
import com.courier.calltracker.data.CustomerDao
import com.courier.calltracker.data.CustomerEntity
import com.courier.calltracker.data.CustomerStatus
import com.courier.calltracker.data.OverlaySizeMode
import com.courier.calltracker.data.ThemeModeOption
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class MainSection(val title: String) {
    ALL("الكل"),
    AREAS("المناطق"),
    ATTEMPTS("محاولات لم يرد"),
    WAITING_LOCATION("بانتظار الموقع"),
    MEETING("مقابلة"),
    VERBAL_CANCEL("كنسل شفهياً"),
    COMPLETED("مكتمل المحاولات"),
    DELIVERED("تم التسليم")
}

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

    // تحديث كاش السرعة الفورية لـ 200+ عميل بكفاءة
    LaunchedEffect(allCustomers) {
        val nextMap = HashMap<String, CustomerEntity>(allCustomers.size + 16)
        for (item in allCustomers) {
            nextMap[item.phoneNumber] = item
        }
        AppDatabase.fastMemoryCache.clear()
        AppDatabase.fastMemoryCache.putAll(nextMap)
    }

    var selectedSection by remember { mutableStateOf(MainSection.ALL) }
    // -1 = الكل، 0 = جديد (0)، 1..N = محاولة 1..N
    var selectedAttemptSubTab by remember { mutableStateOf(-1) }
    var selectedAreaIndex by remember { mutableStateOf(0) }
    // -1 = الكل، 0 = لم يتصل به، 1، 2، 3
    var selectedAreaCallSubTab by remember { mutableStateOf(-1) }
    var urgentOnlyFilter by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    var showSettingsDialog by remember { mutableStateOf(false) }
    var showAddBulkDialog by remember { mutableStateOf(false) }
    var showSummaryDialog by remember { mutableStateOf(false) }
    var showConfirmResetDialog by remember { mutableStateOf(false) }
    var noteTarget by remember { mutableStateOf<CustomerEntity?>(null) }
    var meetingTarget by remember { mutableStateOf<CustomerEntity?>(null) }
    var whatsappTarget by remember { mutableStateOf<CustomerEntity?>(null) }
    var areaAssignTarget by remember { mutableStateOf<CustomerEntity?>(null) }

    var sequentialActive by remember { mutableStateOf(false) }
    var sequentialQueueIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var sequentialIndex by remember { mutableStateOf(0) }
    var baselineTimestamp by remember { mutableStateOf(0L) }

    val activeAreaName = settings.areas.getOrNull(
        selectedAreaIndex.coerceIn(0, (settings.areas.size - 1).coerceAtLeast(0))
    ) ?: ""

    val attemptCustomers = remember(allCustomers) {
        allCustomers.filter { it.status == CustomerStatus.PENDING_RETRY }
    }

    val currentTabCustomers = remember(
        allCustomers,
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
            MainSection.ALL -> allCustomers
            MainSection.AREAS -> {
                if (selectedAreaCallSubTab == -1) {
                    allCustomers.filter { it.areaName == activeAreaName }
                } else {
                    allCustomers.filter {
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
            MainSection.WAITING_LOCATION -> allCustomers.filter { it.status == CustomerStatus.WAITING_LOCATION }
            MainSection.MEETING -> allCustomers.filter { it.status == CustomerStatus.MEETING }
            MainSection.VERBAL_CANCEL -> allCustomers.filter { it.status == CustomerStatus.VERBAL_CANCEL }
            MainSection.COMPLETED -> allCustomers.filter { it.status == CustomerStatus.COMPLETED_3X }
            MainSection.DELIVERED -> allCustomers.filter { it.status == CustomerStatus.DELIVERED }
        }

        val q = searchQuery.trim()
        baseList
            .asSequence()
            .filter { !urgentOnlyFilter || it.isUrgent }
            .filter { item ->
                val qMatch = q.isEmpty() ||
                    item.phoneNumber.contains(q) ||
                    item.quickNote.contains(q, ignoreCase = true) ||
                    item.areaName.contains(q, ignoreCase = true) ||
                    item.meetingPlace.contains(q, ignoreCase = true) ||
                    item.dispositionReason.contains(q, ignoreCase = true) ||
                    (q.contains("مستعجل") && item.isUrgent)
                val fMatch = focusedCustomerId == null || item.id == focusedCustomerId || selectedSection != MainSection.ATTEMPTS
                qMatch && fMatch
            }
            .sortedWith(compareByDescending<CustomerEntity> { it.isUrgent }.thenByDescending { it.updatedAt })
            .toList()
    }

    LaunchedEffect(sequentialActive, sequentialIndex, baselineTimestamp, allCustomers) {
        if (!sequentialActive) return@LaunchedEffect
        val currentId = sequentialQueueIds.getOrNull(sequentialIndex) ?: run {
            sequentialActive = false
            return@LaunchedEffect
        }
        val currentObj = allCustomers.find { it.id == currentId }
        if (currentObj != null && currentObj.updatedAt > baselineTimestamp) {
            delay(1800L)
            val nextIdx = sequentialIndex + 1
            val nextId = sequentialQueueIds.getOrNull(nextIdx)
            val nextObj = allCustomers.find { it.id == nextId }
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
                        "RoutePulse (${allCustomers.size})",
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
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
                                    val nextObj = allCustomers.find { it.id == nextId }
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
                placeholder = { Text("بحث بالرقم، المنطقة، الملاحظة، أو مستعجل...") },
                singleLine = true
            )

            // التبويبات الرئيسية (الكل أولاً ثم باقي الأقسام)
            ScrollableTabRow(
                selectedTabIndex = MainSection.entries.indexOf(selectedSection)
            ) {
                MainSection.entries.forEach { section ->
                    val count = when (section) {
                        MainSection.ALL -> allCustomers.size
                        MainSection.AREAS -> allCustomers.count { it.areaName.isNotBlank() }
                        MainSection.ATTEMPTS -> attemptCustomers.size
                        MainSection.WAITING_LOCATION -> allCustomers.count { it.status == CustomerStatus.WAITING_LOCATION }
                        MainSection.MEETING -> allCustomers.count { it.status == CustomerStatus.MEETING }
                        MainSection.VERBAL_CANCEL -> allCustomers.count { it.status == CustomerStatus.VERBAL_CANCEL }
                        MainSection.COMPLETED -> allCustomers.count { it.status == CustomerStatus.COMPLETED_3X }
                        MainSection.DELIVERED -> allCustomers.count { it.status == CustomerStatus.DELIVERED }
                    }
                    Tab(
                        selected = selectedSection == section,
                        onClick = { selectedSection = section },
                        text = { Text("${section.title} ($count)") }
                    )
                }
            }

            // التبويبات الفرعية لقسم المناطق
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
                            val areaTotal = allCustomers.count { it.areaName == area }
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

                    // أول خيار فرعي داخل كل منطقة هو "الكل" ثم "لم يُتصل به" ثم 1، 2، 3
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
                                allCustomers.count { it.areaName == activeAreaName }
                            } else {
                                allCustomers.count { it.areaName == activeAreaName && it.areaCallCount == callCode }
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

            // التبويبات الفرعية للمحاولات: أول خيار هو "الكل" ثم "جديد (0)" ثم "محاولة 1..N"
            if (selectedSection == MainSection.ATTEMPTS) {
                val maxAtt = settings.maxAttempts
                val attemptTabCodes = listOf(-1) + (0..maxAtt).toList()
                val selectedAttemptIdx = attemptTabCodes.indexOf(selectedAttemptSubTab).coerceAtLeast(0)
                ScrollableTabRow(
                    selectedTabIndex = selectedAttemptIdx
                ) {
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
                    CustomerItemCard(
                        customer = customer,
                        maxAttempts = settings.maxAttempts,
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
                        onNoteClick = { noteTarget = customer },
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

    // نافذة إضافة أرقام دفعة واحدة بسرعة لـ 200+ رقم
    if (showAddBulkDialog) {
        var rawText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddBulkDialog = false },
            title = { Text("إضافة أرقام دفعة واحدة (200+ رقم)") },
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
                        .distinct()

                    scope.launch {
                        val existingSet = dao.getAllOnce().map { it.phoneNumber }.toHashSet()
                        tokens.forEach { num ->
                            if (!existingSet.contains(num)) {
                                val entity = CustomerEntity(
                                    phoneNumber = num,
                                    attemptsCount = 0,
                                    maxAttempts = settings.maxAttempts,
                                    status = CustomerStatus.PENDING_RETRY,
                                    quickNote = "جاهز للاتصال"
                                )
                                val id = dao.insert(entity)
                                AppDatabase.fastMemoryCache[num] = entity.copy(id = id)
                            }
                        }
                        Toast.makeText(context, "تمت معالجة ${tokens.size} رقم", Toast.LENGTH_SHORT).show()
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
            appendLine("ملخص الوردية:")
            appendLine("إجمالي العملاء: ${allCustomers.size}")
            appendLine("تم التسليم: ${allCustomers.count { it.status == CustomerStatus.DELIVERED }}")
            appendLine("بانتظار الموقع: ${allCustomers.count { it.status == CustomerStatus.WAITING_LOCATION }}")
            appendLine("مقابلة: ${allCustomers.count { it.status == CustomerStatus.MEETING }}")
            appendLine("كنسل شفهياً: ${allCustomers.count { it.status == CustomerStatus.VERBAL_CANCEL }}")
            appendLine("مكتمل المحاولات: ${allCustomers.count { it.status == CustomerStatus.COMPLETED_3X }}")
        }
        AlertDialog(
            onDismissRequest = { showSummaryDialog = false },
            title = { Text("ملخص اليوم") },
            text = { Text(summaryText) },
            confirmButton = {
                Button(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("daily_summary", summaryText))
                    Toast.makeText(context, "تم نسخ الملخص", Toast.LENGTH_SHORT).show()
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
                    Text("تصفير اليوم", color = Color(0xFFEF4444))
                }
            }
        )
    }

    if (showConfirmResetDialog) {
        var confirmInput by remember { mutableStateOf("") }
        val isYesTyped = confirmInput.trim() == "Yes"

        AlertDialog(
            onDismissRequest = { showConfirmResetDialog = false },
            title = { Text("تأكيد مسح جميع بيانات اليوم") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("تحذير: سيتم مسح جميع الأرقام والملاحظات نهائياً. اكتب كلمة Yes بالضبط لتفعيل زر التصفير:")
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
                        Toast.makeText(context, "تم تصفير بيانات اليوم", Toast.LENGTH_SHORT).show()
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
                        label = { Text("عدد المحاولات (مثلاً 3 أو 4 أو 5)") },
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

                    settings.updateGeneralSettings(
                        newMaxAttempts = parsedAttempts,
                        newRetryDelayMinutes = parsedDelay,
                        newRingAlertSeconds = parsedRing,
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
    onCall: () -> Unit,
    onWhatsAppClick: () -> Unit,
    onToggleUrgent: () -> Unit,
    onAreaClick: () -> Unit,
    onMeetingClick: () -> Unit,
    onNoteClick: () -> Unit,
    onVerbalCancel: () -> Unit,
    onWaitingLocation: () -> Unit,
    onDelivered: () -> Unit
) {
    val isDark = isSystemInDarkTheme()

    val bgColor = if (isDark) {
        when {
            customer.isUrgent -> Color(0xFF4C1D24)
            customer.status == CustomerStatus.MEETING -> Color(0xFF133B3A)
            customer.status == CustomerStatus.VERBAL_CANCEL -> Color(0xFF3F1D24)
            customer.status == CustomerStatus.WAITING_LOCATION -> Color(0xFF3E3117)
            customer.status == CustomerStatus.DELIVERED -> Color(0xFF163826)
            else -> Color(0xFF1E293B)
        }
    } else {
        when {
            customer.isUrgent -> Color(0xFFFFCDD2)
            customer.status == CustomerStatus.MEETING -> Color(0xFFE0F2F1)
            customer.status == CustomerStatus.VERBAL_CANCEL -> Color(0xFFFFEBEE)
            customer.status == CustomerStatus.WAITING_LOCATION -> Color(0xFFFFF8E1)
            customer.status == CustomerStatus.DELIVERED -> Color(0xFFE8F5E9)
            else -> Color(0xFFF1F5F9)
        }
    }

    val primaryTextColor = if (isDark) Color(0xFFF8FAFC) else Color(0xFF0F172A)
    val secondaryTextColor = if (isDark) Color(0xFFCBD5E1) else Color(0xFF334155)

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = bgColor)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (customer.isUrgent) "⭐ ${customer.phoneNumber}" else customer.phoneNumber,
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

            if (customer.areaName.isNotBlank()) {
                Text(
                    text = "المنطقة: ${customer.areaName} (اتصالات المنطقة: ${customer.areaCallCount})",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isDark) Color(0xFF7DD3FC) else Color(0xFF0369A1)
                )
            }

            customer.lastCallTimestamp?.let { ts ->
                Text(
                    text = "آخر اتصال: ${formatTime(ts)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryTextColor
                )
            }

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

            Spacer(modifier = Modifier.height(4.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = onToggleUrgent,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text(if (customer.isUrgent) "إلغاء عاجل" else "مستعجل", maxLines = 1, color = primaryTextColor)
                }
                OutlinedButton(
                    onClick = onAreaClick,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("منطقة", maxLines = 1, color = primaryTextColor)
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
