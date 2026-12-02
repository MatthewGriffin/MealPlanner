package com.example.chatgpt_mealplanner.feature.spend

import android.net.Uri
import com.example.chatgpt_mealplanner.core.database.entity.ReceiptSpendEntity
import com.example.chatgpt_mealplanner.core.database.entity.ReceiptSpendItemEntity
import com.example.chatgpt_mealplanner.core.receipt.FakeReceiptSpendDao
import com.example.chatgpt_mealplanner.core.receipt.ReceiptOcrResult
import com.example.chatgpt_mealplanner.core.receipt.ReceiptOcrService
import com.example.chatgpt_mealplanner.core.service.FakeInventoryDao
import com.example.chatgpt_mealplanner.core.service.FakeShoppingDao
import com.example.chatgpt_mealplanner.core.service.FakeTransactionRunner
import com.example.chatgpt_mealplanner.core.service.ReceiptSpendDomainServiceImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.YearMonth

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class ReceiptSpendMonthSelectionTest {
    private val dao = FakeReceiptSpendDao()

    @Before fun setUp() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun spend(id: String, month: YearMonth, pence: Long, retailer: String = "TESCO") = ReceiptSpendEntity(
        id = id, retailerId = retailer, purchasedAt = "$month-10", totalMinorPence = pence, subtotalMinorPence = pence,
        discountMinorPence = 0, itemCount = 1, fingerprint = "fp-$id", createdAt = 1L, currencyCode = "GBP"
    )

    private fun item(spendId: String, name: String, pence: Long, category: String = "PRODUCE") = ReceiptSpendItemEntity(
        id = "i-$spendId-$name", receiptSpendId = spendId, rawDescription = name, normalizedDescription = name,
        lineAmountMinorPence = pence, quantity = 1, unitPriceMinorPence = pence, category = category, isDiscount = false, createdAt = 1L
    )

    private fun viewModel() = ReceiptSpendViewModel(
        ocrService = object : ReceiptOcrService {
            override suspend fun recognizeTextFromUri(imageUri: Uri): ReceiptOcrResult = error("not used")
        },
        spendDomainService = ReceiptSpendDomainServiceImpl(dao, FakeTransactionRunner()),
        receiptSpendDao = dao,
        inventoryDao = FakeInventoryDao(),
        shoppingDao = FakeShoppingDao()
    )

    @Test
    fun anEarlierMonthCanBeOpenedAndComparedWithTheOneBefore() = runBlocking {
        val now = YearMonth.now()
        val past = now.minusMonths(3)
        val before = now.minusMonths(4)
        dao.saveReceiptSpendWithItems(spend("a", past, 5000), listOf(item("a", "apples", 5000)))
        dao.saveReceiptSpendWithItems(spend("b", before, 4000), listOf(item("b", "apples", 4000)))
        dao.saveReceiptSpendWithItems(spend("c", now, 1000), listOf(item("c", "bread", 1000)))
        val vm = viewModel()

        assertTrue(vm.uiState.value.dashboardState.isCurrentMonth)
        assertEquals(1000L, vm.uiState.value.dashboardState.thisMonthNetPaidPence)

        vm.selectMonth(past.toString())
        val d = vm.uiState.value.dashboardState
        assertEquals(past.toString(), d.selectedMonth)
        assertEquals(5000L, d.thisMonthNetPaidPence)
        assertEquals(4000L, d.lastMonthNetPaidPence)
        assertEquals(25.0, d.percentageChange, 0.001)
        assertEquals(4000L, d.categoryBreakdown.single().previousPence)
        assertEquals("apples", d.topItems.single().name)
        assertEquals(12, d.monthlyTotals.size)
        assertEquals(past.toString(), d.monthlyTotals.last().month)
        assertTrue(d.availableMonths.containsAll(listOf(now.toString(), past.toString(), before.toString())))
    }
}
