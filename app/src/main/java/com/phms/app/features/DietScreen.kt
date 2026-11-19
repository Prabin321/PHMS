package com.phms.app.features

import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import java.time.LocalDate
import java.util.Locale

private enum class DietTab(val label: String) {
    FOOD("Food Tracker"), CALORIES("Calorie Tracker"), WEIGHT("Weight Tracker")
}

@Composable
internal fun DietScreen(store: HealthStore, userId: String, onExit: () -> Unit) {
    val day = LocalDate.now().toString()
    var tab by remember { mutableStateOf(DietTab.FOOD) }
    var diet by remember { mutableStateOf<DietDay?>(null) }
    var weights by remember { mutableStateOf<List<Weight>>(emptyList()) }
    val task = rememberScreenTask()
    BackHandler(enabled = !task.busy) { onExit() }

    fun reload() = task.run({ store.dietDay(userId, day) to store.weights(userId) }) {
        diet = it.first
        weights = it.second
    }
    LaunchedEffect(userId, day) { reload() }

    FeaturePage {
        Heading("Diet")
        TextButton(onClick = onExit, enabled = !task.busy) { Text("Exit screen") }
        Choice("Tracker", tab, DietTab.entries, { it.label }) { if (!task.busy) tab = it }
        if (task.error.isNotEmpty()) Text(task.error)
        val current = diet
        if (current == null) {
            Button(onClick = { reload() }, enabled = !task.busy) { Text("Load diet") }
        } else {
            when (tab) {
                DietTab.FOOD -> FoodTracker(store, userId, day, current, task) { diet = it }
                DietTab.CALORIES -> CalorieTracker(store, userId, day, current, task) { diet = it }
                DietTab.WEIGHT -> WeightTracker(store, userId, day, weights, task) { weights = it }
            }
        }
    }
}

@Composable
private fun FoodTracker(
    store: HealthStore, userId: String, day: String, diet: DietDay,
    task: ScreenTask, refresh: (DietDay) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var calories by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<Pair<Food, Long>?>(null) }

    fun clear() {
        name = ""
        calories = ""
        type = ""
        error = ""
    }

    fun submit(food: Food, confirmed: Boolean) {
        task.run({
            val warning = store.addFood(userId, food, confirmed)
            warning to if (warning == null) store.dietDay(userId, day) else null
        }) { (warning, updated) ->
            pending = warning?.let { food to it }
            if (updated != null) {
                refresh(updated)
                clear()
            }
        }
    }

    Text("Today's diet plan · ${diet.plan.name.ifBlank { "Unspecified" }}")
    Text("Food total · ${diet.foodTotal} kcal")
    Text("Current intake · ${diet.intake} kcal")
    Text("Daily target · ${diet.plan.target?.let { "$it kcal" } ?: "Set in Calorie Tracker"}")
    Field("Food name", name) { name = it }
    Field("Calories (kcal)", calories) { calories = it }
    Field("Diet type", type) { type = it }
    if (error.isNotEmpty()) Text(error)
    FormButtons("Save food", task.busy, {
        val amount = calories.trim().toIntOrNull()
        if (name.isBlank() || type.isBlank() || amount == null || amount < 0) {
            error = "Enter a food name, diet type, and whole number of calories."
        } else {
            error = ""
            submit(Food(name.trim(), amount, type.trim(), day), false)
        }
    }, { clear() })

    HorizontalDivider()
    Text("Today's foods")
    if (diet.foods.isEmpty()) Text("No foods saved today.")
    diet.foods.forEach { food -> Text("${food.name} · ${food.calories} kcal · ${food.dietType}") }

    pending?.let { (food, projected) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Daily calorie target exceeded") },
            text = { Text("${food.name} would bring today's intake to $projected kcal. Add it anyway?") },
            confirmButton = { TextButton(onClick = { pending = null; submit(food, true) }) { Text("Yes") } },
            dismissButton = { TextButton(onClick = { pending = null; clear() }) { Text("No") } }
        )
    }
}

@Composable
private fun CalorieTracker(
    store: HealthStore, userId: String, day: String, diet: DietDay,
    task: ScreenTask, refresh: (DietDay) -> Unit
) {
    val plan = diet.plan
    var name by remember(plan) { mutableStateOf(plan.name) }
    var target by remember(plan) { mutableStateOf(plan.target?.toString().orEmpty()) }
    var intake by remember(diet) { mutableStateOf(diet.intake.toString()) }
    var burned by remember(plan) { mutableStateOf(plan.burned.toString()) }
    var error by remember { mutableStateOf("") }

    Text("Daily summary")
    Text("Food total · ${diet.foodTotal} kcal")
    Text("Current intake · ${diet.intake} kcal")
    Text("Calories burned · ${plan.burned} kcal")
    Field("Diet plan name", name) { name = it }
    Field("Daily target (kcal)", target) { target = it }
    Field("Current intake (kcal)", intake) { intake = it }
    Field("Calories burned (kcal)", burned) { burned = it }
    if (error.isNotEmpty()) Text(error)
    FormButtons("Save plan", task.busy, {
        val limit = target.trim().toIntOrNull()
        val consumed = intake.trim().toLongOrNull()
        val used = burned.trim().toIntOrNull()
        if (name.isBlank() || limit == null || limit <= 0 || consumed == null ||
            consumed !in 0..Int.MAX_VALUE.toLong() || used == null || used < 0
        ) {
            error = "Enter the plan name, a positive target, and valid whole numbers for intake and calories burned."
        } else {
            error = ""
            val planName = name.trim()
            task.run({
                store.savePlan(userId, day, planName, limit, consumed, used)
                store.dietDay(userId, day)
            }, refresh)
        }
    }, {
        name = plan.name
        target = plan.target?.toString().orEmpty()
        intake = diet.intake.toString()
        burned = plan.burned.toString()
        error = ""
    })
}

@Composable
private fun WeightTracker(
    store: HealthStore, userId: String, today: String, history: List<Weight>,
    task: ScreenTask, refresh: (List<Weight>) -> Unit
) {
    var weight by remember { mutableStateOf("") }
    var day by remember { mutableStateOf(today) }
    var error by remember { mutableStateOf("") }
    Field("Weight (kg)", weight) { weight = it }
    Field("Date (YYYY-MM-DD)", day) { day = it }
    if (error.isNotEmpty()) Text(error)
    FormButtons("Save weight", task.busy, {
        val kg = weight.trim().toDoubleOrNull()
        val date = runCatching { LocalDate.parse(day.trim()) }.getOrNull()
        if (kg == null || !kg.isFinite() || kg <= 0 || date == null || date.toString().length != 10) {
            error = "Enter a positive weight and a valid date in YYYY-MM-DD format."
        } else {
            error = ""
            task.run({
                store.saveWeight(userId, Weight(date.toString(), kg))
                store.weights(userId)
            }) {
                refresh(it)
                weight = ""
                day = today
            }
        }
    }, { weight = ""; day = today; error = "" })
    HorizontalDivider()
    Text("Weight history")
    if (history.isEmpty()) Text("No weights saved.")
    history.asReversed().forEach { Text("${it.day} · ${it.kilograms} kg") }
    if (history.size >= 2) {
        val delta = history.last().kilograms - history.first().kilograms
        val change = String.format(Locale.US, "%.2f", kotlin.math.abs(delta))
        Text(when {
            delta > 0 -> "Gain since first entry · $change kg"
            delta < 0 -> "Loss since first entry · $change kg"
            else -> "No change since first entry"
        })
    }
}
