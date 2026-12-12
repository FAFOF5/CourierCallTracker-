package com.courier.calltracker.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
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
import com.courier.calltracker.data.AppSettingsStore
import com.courier.calltracker.data.CustomerDao
import com.courier.calltracker.data.CustomerEntity
import com.courier.calltracker.data.CustomerStatus
import com.courier.calltracker.data.ThemeModeOption
import com.courier.calltracker.data.WhatsAppScenario
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class MainSection(val title: String) {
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

    var selectedSection by remember { mutableStateOf(MainSection.ATTEMPTS) }
    var selectedAttemptSubTab by remember { mutableStateOf(1) }
    var searchQuery by remember { mutableStateOf("") }

    var showSettingsDialog by remember { mutableStateOf(false) }
    var showAddBulkDialog by remember { mutableStateOf(false) }
    var showSummaryDialog by remember { mutableStateOf(false) }
    var noteTarget by remember { mutableStateOf<CustomerEntity?>(null) }
    var meetingTarget by remember { mutableStateOf<CustomerEntity?>(null) }
    var whatsappTarget by remember { mutableStateOf<CustomerEntity?>(null) }

    // وضع الاتصال المتتابع (واحد تلو الآخر)
    var sequentialActive by remember { mutableStateOf(false) }
    var sequentialQueueIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var sequentialIndex by remember { mutableStateOf(0) }
    var waitingForCallEnd by remember { mutableStateOf(false) }

    val attemptCustomers = allCustomers
        .filter { it.status == CustomerStatus.PENDING_RETRY }
        .sortedWith(compareByDescending<CustomerEntity> { it.isUrgent }.thenByDescending { it.updatedAt })

    val currentTabCustomers = when (selectedSection) {
        MainSection.ATTEMPTS -> attemptCustomers.filter { it.attemptsCount == selectedAttemptSubTab.coerceAtLeast(1) }
        MainSection.WAITING_LOCATION -> allCustomers.filter { it.status == CustomerStatus.WAITING_LOCATION }
        MainSection.MEETING -> allCustomers.filter { it.status == CustomerStatus.MEETING }
        MainSection.VERBAL_CANCEL -> allCustomers.filter { it.status == CustomerStatus.VERBAL_CANCEL }
        MainSection.COMPLETED -> allCustomers.filter { it.status == CustomerStatus.COMPLETED_3X }
        MainSection.DELIVERED -> allCustomers.filter { it.status == CustomerStatus.DELIVERED }
    }.sortedWith(compareByDescending<CustomerEntity> { it.isUrgent }.thenByDescending { it.updatedAt })
        .filter { item ->
            val qMatch = searchQuery.isBlank() || item.phoneNumber.contains(searchQuery.trim())
            val fMatch = focusedCustomerId == null || item.id == focusedCustomerId || selectedSection != MainSection.ATTEMPTS
            qMatch && fMatch
        }

    // متابعة الانتقال التلقائي للرقم التالي عند تفعيل الاتصال المتتابع
    LaunchedEffect(sequentialActive, sequentialIndex, waitingForCallEnd, allCustomers) {
        if (!sequentialActive || !waitingForCallEnd) return@LaunchedEffect
        val currentId = sequentialQueueIds.getOrNull(sequentialIndex) ?: run {
            sequentialActive = false
            waitingForCallEnd = false
            return@LaunchedEffect
        }
        val updatedCustomer = allCustomers.find { it.id == currentId }
        // إذا تغيرت الحالة أو زاد عدد المحاولات فهذا يعني أن المكالمة انتهت
        if (updatedCustomer != null &&
            (updatedCustomer.status != CustomerStatus.PENDING_RETRY || updatedCustomer.attemptsCount > 0)
        ) {
            delay(2000L)
            waitingForCallEnd = false
            val nextIdx = sequentialIndex + 1
            val nextId = sequentialQueueIds.getOrNull(nextIdx)
            if (nextId != null) {
                sequentialIndex = nextIdx
                allCustomers.find { it.id == nextId }?.let { nextCust ->
                    waitingForCallEnd = true
                    dialNumber(context, nextCust.phoneNumber)
                }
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
                        "متابع المندوب (${allCustomers.size})",
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
                    TextButton(onClick = { showAddBulkDialog = true }) {
                        Text("+ أرقام")
                    }
                    TextButton(onClick = { showSummaryDialog = true }) {
                        Text("ملخص")
                    }
                    TextButton(onClick = { showSettingsDialog = true }) {
                        Text("الإعدادات")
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
                                    if (nextId != null) {
                                        sequentialIndex = nextIdx
                                        allCustomers.find { it.id == nextId }?.let {
                                            waitingForCallEnd = true
                                            dialNumber(context, it.phoneNumber)
                                        }
                                    } else {
                                        sequentialActive = false
                                        waitingForCallEnd = false
                                    }
                                }
                            ) {
                                Text("تخطي")
                            }
                            Button(
                                onClick = {
                                    sequentialActive = false
                                    waitingForCallEnd = false
                                },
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
                placeholder = { Text("بحث برقم العميل أو ملاحظة...") },
                singleLine = true
            )

            // التبويبات الرئيسية
            ScrollableTabRow(
                selectedTabIndex = MainSection.entries.indexOf(selectedSection)
            ) {
                MainSection.entries.forEach { section ->
                    val count = when (section) {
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

            // التبويبات الفرعية للمحاولات (محاولة 1، محاولة 2، محاولة 3...) حسب عدد المحاولات المحدد
            if (selectedSection == MainSection.ATTEMPTS) {
                val maxAtt = settings.maxAttempts
                ScrollableTabRow(
                    selectedTabIndex = (selectedAttemptSubTab - 1).coerceIn(0, (maxAtt - 1).coerceAtLeast(0))
                ) {
                    (1..maxAtt).forEach { attemptNum ->
                        val subCount = attemptCustomers.count { it.attemptsCount == attemptNum }
                        Tab(
                            selected = selectedAttemptSubTab == attemptNum,
                            onClick = { selectedAttemptSubTab = attemptNum },
                            text = { Text("محاولة $attemptNum ($subCount)") }
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "المتاحون في محاولة $selectedAttemptSubTab: ${currentTabCustomers.size}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Button(
                        onClick = {
                            val queue = currentTabCustomers.map { it.id }
                            if (queue.isNotEmpty()) {
                                sequentialQueueIds = queue
                                sequentialIndex = 0
                                sequentialActive = true
                                waitingForCallEnd = true
                                currentTabCustomers.firstOrNull()?.let {
                                    dialNumber(context, it.phoneNumber)
                                }
                            } else {
                                Toast.makeText(context, "لا يوجد أرقام في هذا التبويب", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        Text("اتصال متتابع ▶")
                    }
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
                        onCall = { dialNumber(context, customer.phoneNumber) },
                        onWhatsAppClick = { whatsappTarget = customer },
                        onToggleUrgent = {
                            scope.launch {
                                dao.update(
                                    customer.copy(
                                        isUrgent = !customer.isUrgent,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                            }
                        },
                        onMeetingClick = { meetingTarget = customer },
                        onNoteClick = { noteTarget = customer },
                        onVerbalCancel = {
                            scope.launch {
                                dao.update(
                                    customer.copy(
                                        status = CustomerStatus.VERBAL_CANCEL,
                                        quickNote = "كنسل شفهياً",
                                        nextRetryTimestamp = null,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                            }
                        },
                        onWaitingLocation = {
                            val now = System.currentTimeMillis()
                            scope.launch {
                                dao.update(
                                    customer.copy(
                                        status = CustomerStatus.WAITING_LOCATION,
                                        quickNote = "بيرسل الموقع",
                                        locationPromisedAt = now,
                                        nextRetryTimestamp = null,
                                        updatedAt = now
                                    )
                                )
                            }
                        },
                        onDelivered = {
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

    // نافذة إضافة رقم أو عدة أرقام دفعة واحدة
    if (showAddBulkDialog) {
        var rawText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddBulkDialog = false },
            title = { Text("إضافة رقم أو قائمة أرقام") },
            text = {
                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("الصق أرقام العملاء هنا (يفصل بينها تلقائياً)...") }
                )
            },
            confirmButton = {
                Button(onClick = {
                    val tokens = rawText.split(Regex("[^+0-9]+"))
                        .map { it.trim() }
                        .filter { it.length >= 7 }
                        .distinct()

                    scope.launch {
                        tokens.forEach { num ->
                            if (dao.findByPhone(num) == null) {
                                dao.insert(
                                    CustomerEntity(
                                        phoneNumber = num,
                                        attemptsCount = 0,
                                        maxAttempts = settings.maxAttempts,
                                        status = CustomerStatus.PENDING_RETRY,
                                        quickNote = "جاهز للاتصال (محاولة 0/${settings.maxAttempts})"
                                    )
                                )
                            }
                        }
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

    // نافذة "يقابلني" مع المكان
    meetingTarget?.let { target ->
        var place by remember(target.id) { mutableStateOf(target.meetingPlace) }
        val quickPlaces = listOf("الدغارير", "حكمي", "أبو حجر", "صامطة")
        AlertDialog(
            onDismissRequest = { meetingTarget = null },
            title = { Text("حالة مقابلة: ${target.phoneNumber}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        quickPlaces.take(2).forEach { p ->
                            FilterChip(
                                selected = place == p,
                                onClick = { place = p },
                                label = { Text(p) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        quickPlaces.drop(2).forEach { p ->
                            FilterChip(
                                selected = place == p,
                                onClick = { place = p },
                                label = { Text(p) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = place,
                        onValueChange = { place = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("اكتب مكان المقابلة (مثلاً: يقابلني الدغارير)...") }
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val finalPlace = place.trim().ifBlank { "مكان متفق عليه" }
                    scope.launch {
                        dao.update(
                            target.copy(
                                status = CustomerStatus.MEETING,
                                meetingPlace = finalPlace,
                                quickNote = "يقابلني: $finalPlace",
                                nextRetryTimestamp = null,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                    }
                    meetingTarget = null
                }) {
                    Text("تثبيت في مقابلة")
                }
            },
            dismissButton = {
                TextButton(onClick = { meetingTarget = null }) { Text("إلغاء") }
            }
        )
    }

    // نافذة الملاحظات السريعة وأسباب عدم الرد
    noteTarget?.let { target ->
        var note by remember(target.id) { mutableStateOf(target.quickNote) }
        var reason by remember(target.id) { mutableStateOf(target.dispositionReason) }
        val reasons = listOf("مشغول", "مغلق", "خارج التغطية", "رقم خطأ")

        AlertDialog(
            onDismissRequest = { noteTarget = null },
            title = { Text("ملاحظة وحالة: ${target.phoneNumber}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("سبب عدم الرد / الوسم السريع:", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        reasons.take(2).forEach { r ->
                            FilterChip(
                                selected = reason == r,
                                onClick = { reason = if (reason == r) "" else r },
                                label = { Text(r) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        reasons.drop(2).forEach { r ->
                            FilterChip(
                                selected = reason == r,
                                onClick = { reason = if (reason == r) "" else r },
                                label = { Text(r) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("ملاحظة سريعة (كنسل / بيرسل الموقع / سعر / ملاحظة)...") }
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
                        dao.update(
                            target.copy(
                                dispositionReason = reason,
                                quickNote = note.trim(),
                                status = computedStatus,
                                nextRetryTimestamp = if (computedStatus == CustomerStatus.PENDING_RETRY) target.nextRetryTimestamp else null,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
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

    // نافذة اختيار سيناريو الواتساب (من السيناريوهات 1 إلى 6)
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

    // نافذة ملخص اليوم وتصفير القائمة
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
                    Text("نسخ")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    scope.launch { dao.clearAll() }
                    showSummaryDialog = false
                }) {
                    Text("تصفير اليوم", color = Color(0xFFC62828))
                }
            }
        )
    }

    // شاشة الإعدادات الكاملة (المحاولات، مدة الانتظار، مؤقت الرنين، الوضع الليلي/النهاري، اللائحة العائمة، وسيناريوهات الواتساب 1-6)
    if (showSettingsDialog) {
        var attemptsInput by remember { mutableStateOf(settings.maxAttempts.toString()) }
        var delayMinutesInput by remember { mutableStateOf(settings.retryDelayMinutes.toString()) }
        var ringSecInput by remember { mutableStateOf(settings.ringAlertSeconds.toString()) }
        var themeChoice by remember { mutableStateOf(settings.themeMode) }
        var overlayChoice by remember { mutableStateOf(settings.floatingOverlayEnabled) }
        var draftScenarios by remember { mutableStateOf(settings.scenarios) }

        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("الإعدادات الكاملة") },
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
                        label = { Text("مدة انتظار الرنين قبل التنبيه (بالثواني)") },
                        singleLine = true
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("اللائحة العائمة أثناء المكالمة")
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
                        newOverlayEnabled = overlayChoice
                    )
                    settings.saveScenarios(draftScenarios)
                    selectedAttemptSubTab = 1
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
    onMeetingClick: () -> Unit,
    onNoteClick: () -> Unit,
    onVerbalCancel: () -> Unit,
    onWaitingLocation: () -> Unit,
    onDelivered: () -> Unit
) {
    val bgColor = when {
        customer.isUrgent -> Color(0xFFFFCDD2)
        customer.status == CustomerStatus.MEETING -> Color(0xFFE0F2F1)
        customer.status == CustomerStatus.VERBAL_CANCEL -> Color(0xFFFFEBEE)
        customer.status == CustomerStatus.WAITING_LOCATION -> Color(0xFFFFF8E1)
        customer.status == CustomerStatus.DELIVERED -> Color(0xFFE8F5E9)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }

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
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "محاولة ${customer.attemptsCount}/$maxAttempts",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }

            customer.lastCallTimestamp?.let { ts ->
                Text(
                    text = "آخر اتصال: ${formatTime(ts)}",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            if (customer.dispositionReason.isNotBlank()) {
                Text(
                    text = "السبب: ${customer.dispositionReason}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold
                )
            }

            if (customer.meetingPlace.isNotBlank()) {
                Text(
                    text = "مكان المقابلة: ${customer.meetingPlace}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold
                )
            }

            if (customer.quickNote.isNotBlank()) {
                Text(
                    text = "ملاحظة: ${customer.quickNote}",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = onToggleUrgent,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text(if (customer.isUrgent) "إلغاء عاجل" else "مستعجل", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onMeetingClick,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("يقابلني", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onNoteClick,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("ملاحظة", maxLines = 1)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = onVerbalCancel,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("كنسل", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onWaitingLocation,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("بيرسل موقع", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onDelivered,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("تم التسليم", maxLines = 1)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = onCall,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1565C0))
                ) {
                    Text("اتصال")
                }
                Button(
                    onClick = onWhatsAppClick,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                ) {
                    Text("واتساب")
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

