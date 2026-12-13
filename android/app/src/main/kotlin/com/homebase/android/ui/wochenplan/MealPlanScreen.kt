package com.homebase.android.ui.wochenplan

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homebase.android.R
import com.homebase.android.data.model.RecipeDto
import com.homebase.android.ui.components.HbAppBar
import com.homebase.android.ui.components.HbBottomSheet
import com.homebase.android.ui.components.HbButton
import com.homebase.android.ui.components.HbButtonSize
import com.homebase.android.ui.components.HbButtonVariant
import com.homebase.android.ui.components.HbCard
import com.homebase.android.ui.components.HbFab
import com.homebase.android.ui.components.HbIcon
import com.homebase.android.ui.components.HbIconButton
import com.homebase.android.ui.components.HbScreenScaffold
import com.homebase.android.ui.components.HbTextField
import com.homebase.android.ui.components.HbToast
import com.homebase.android.ui.components.HbIcons
import com.homebase.android.ui.components.HbRadiusSm
import com.homebase.android.ui.theme.Hb
import com.homebase.android.ui.theme.HbType
import com.homebase.android.ui.util.Format
import kotlinx.coroutines.delay
import java.time.LocalDate

private fun slotLabelRes(slot: String): Int = when (slot) {
    "BREAKFAST" -> R.string.meal_plan_slot_breakfast
    "LUNCH" -> R.string.meal_plan_slot_lunch
    else -> R.string.meal_plan_slot_dinner
}

@Composable
fun MealPlanScreen(
    viewModel: MealPlanViewModel,
    onOpenDrawer: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // (date, slot) currently being edited in the picker; null = picker closed.
    var picking by remember { mutableStateOf<Pair<String, String>?>(null) }
    var addingToShopping by remember { mutableStateOf(false) }
    var toastMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(toastMsg) { if (toastMsg != null) { delay(2600); toastMsg = null } }
    LaunchedEffect(state.error) { if (state.error != null) { delay(3000); viewModel.clearError() } }

    HbScreenScaffold(
        appBar = {
            HbAppBar(
                title = stringResource(R.string.meal_plan_title),
                eyebrow = stringResource(R.string.meal_plan_eyebrow),
                onLeft = onOpenDrawer,
            )
        },
        fab = {
            if (state.entries.isNotEmpty()) {
                HbFab(
                    onClick = { addingToShopping = true },
                    label = stringResource(R.string.meal_plan_add_to_shopping),
                    icon = HbIcons.cart,
                )
            }
        },
        overlay = {
            picking?.let { (date, slot) ->
                val current = state.entryFor(date, slot)
                RecipePickerSheet(
                    recipes = state.recipes,
                    currentRecipeId = current?.recipeId,
                    currentDishTitle = current?.dishTitle,
                    currentServings = current?.servings,
                    dateLabel = Format.longWeekdayDate(LocalDate.parse(date)),
                    slotLabel = stringResource(slotLabelRes(slot)),
                    onConfirmRecipe = { recipeId, servings -> viewModel.setSlot(date, slot, recipeId, null, servings); picking = null },
                    onConfirmText = { text -> viewModel.setSlot(date, slot, null, text, null); picking = null },
                    onRemove = { viewModel.clearSlot(date, slot); picking = null },
                    onDismiss = { picking = null },
                )
            }
            if (addingToShopping) {
                AddToShoppingSheet(
                    state = state,
                    onAdd = { listId ->
                        addingToShopping = false
                        viewModel.addWeekToShopping(listId) { added, merged ->
                            val parts = buildList {
                                if (added > 0) add(context.getString(R.string.meal_plan_added, added))
                                if (merged > 0) add(context.getString(R.string.meal_plan_merged, merged))
                            }
                            toastMsg = if (parts.isEmpty()) context.getString(R.string.meal_plan_nothing_added)
                            else parts.joinToString(" · ")
                        }
                    },
                    onDismiss = { addingToShopping = false },
                )
            }
            val toast = state.error ?: toastMsg
            if (toast != null) HbToast(message = toast, icon = if (state.error != null) null else HbIcons.checkCircle)
        },
    ) {
        WeekNavRow(
            weekStart = state.weekStart,
            onPrev = viewModel::prevWeek,
            onNext = viewModel::nextWeek,
            onToday = viewModel::goToday,
        )
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state.weekDates.forEach { day ->
                DayCard(
                    day = day,
                    entryFor = { slot -> state.entryFor(day.toString(), slot) },
                    onPick = { slot -> picking = day.toString() to slot },
                    onRemove = { slot -> viewModel.clearSlot(day.toString(), slot) },
                )
            }
        }
    }
}

@Composable
private fun WeekNavRow(weekStart: LocalDate, onPrev: () -> Unit, onNext: () -> Unit, onToday: () -> Unit) {
    val thisMonday = LocalDate.now().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
    // .isEqual() (not ==) on java.time.LocalDate — Kotlin 2.2 warns on == for value types.
    val rel = when {
        weekStart.isEqual(thisMonday) -> stringResource(R.string.meal_plan_this_week)
        weekStart.isEqual(thisMonday.minusWeeks(1)) -> stringResource(R.string.meal_plan_last_week)
        else -> null
    }
    val range = "${Format.shortDate(weekStart)} – ${Format.shortDate(weekStart.plusDays(6))}"
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        HbIconButton(HbIcons.chevronLeft, onPrev, contentDescription = stringResource(R.string.cd_prev_week))
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            if (rel != null) Text(rel, style = HbType.eyebrow, color = Hb.accentInk)
            Text(range, style = HbType.body.copy(fontWeight = FontWeight.SemiBold), color = Hb.ink)
        }
        HbIconButton(HbIcons.chevronRight, onNext, contentDescription = stringResource(R.string.cd_next_week))
        HbButton(stringResource(R.string.meal_plan_today), onToday, variant = HbButtonVariant.Ghost, size = HbButtonSize.Sm)
    }
}

@Composable
private fun DayCard(
    day: LocalDate,
    entryFor: (String) -> com.homebase.android.data.model.MealPlanEntryDto?,
    onPick: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    val today = day.isEqual(LocalDate.now())
    HbCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                Format.longWeekdayDate(day),
                style = HbType.body.copy(fontWeight = FontWeight.SemiBold),
                color = if (today) Hb.accentInk else Hb.ink,
            )
            MEAL_SLOTS.forEach { slot ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(slotLabelRes(slot)),
                        style = HbType.meta,
                        color = Hb.ink2,
                        modifier = Modifier.width(72.dp),
                    )
                    val entry = entryFor(slot)
                    if (entry != null) {
                        Row(
                            Modifier
                                .weight(1f)
                                .clip(HbRadiusSm)
                                .background(Hb.accentSoft, HbRadiusSm)
                                .clickable { onPick(slot) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                // recipe title, or the free-text dish name (#293)
                                entry.recipeTitle ?: entry.dishTitle.orEmpty(),
                                style = HbType.body.copy(fontWeight = FontWeight.Medium),
                                color = Hb.ink,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            // chosen portions, only when set to a non-default count (#261)
                            entry.servings?.let {
                                Text(
                                    stringResource(R.string.meal_plan_servings_short, it),
                                    style = HbType.small,
                                    color = Hb.accentInk,
                                    maxLines = 1,
                                )
                            }
                        }
                        HbIconButton(HbIcons.x, { onRemove(slot) }, iconSize = 18.dp, contentDescription = stringResource(R.string.cd_remove))
                    } else {
                        Row(
                            Modifier
                                .weight(1f)
                                .clip(HbRadiusSm)
                                .border(1.dp, Hb.line, HbRadiusSm)
                                .clickable { onPick(slot) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            HbIcon(HbIcons.plus, size = 16.dp, tint = Hb.ink3)
                            Text(stringResource(R.string.meal_plan_add_meal), style = HbType.body, color = Hb.ink3)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecipePickerSheet(
    recipes: List<RecipeDto>,
    currentRecipeId: String?,
    currentDishTitle: String?,
    currentServings: Int?,
    dateLabel: String,
    slotLabel: String,
    // servings is the chosen portions, or null to keep the recipe's own servings (1× as authored)
    onConfirmRecipe: (recipeId: String, servings: Int?) -> Unit,
    // a one-off dish typed straight in (#293) — no recipe, no ingredients, no portions
    onConfirmText: (text: String) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    // Editing a free-text entry pre-fills the box so the typed name can be tweaked and re-applied.
    var query by remember(currentDishTitle) { mutableStateOf(currentDishTitle.orEmpty()) }
    val currentRecipe = recipes.firstOrNull { it.id == currentRecipeId }
    // Key the picker state to the slot's current entry so it re-seeds if this sheet is ever reused
    // across slots without remounting (today it remounts per open — defensive).
    var selectedId by remember(currentRecipeId) { mutableStateOf(currentRecipeId) }
    var servings by remember(currentRecipeId, currentServings) {
        mutableStateOf((currentServings ?: currentRecipe?.servings ?: 1).coerceAtLeast(1))
    }
    val selectedRecipe = recipes.firstOrNull { it.id == selectedId }
    val isEditing = currentRecipeId != null || currentDishTitle != null

    val typed = query.trim()
    val needle = typed.lowercase()
    val filtered = if (needle.isEmpty()) recipes else recipes.filter { it.title.lowercase().contains(needle) }

    // Selecting a recipe seeds the stepper: the entry's chosen portions if it's the planned recipe,
    // otherwise that recipe's own authored servings.
    fun select(r: RecipeDto) {
        selectedId = r.id
        servings = (if (r.id == currentRecipeId && currentServings != null) currentServings else r.servings).coerceAtLeast(1)
    }

    HbBottomSheet(
        onDismiss = onDismiss,
        title = "$dateLabel · $slotLabel",
        footer = {
            HbButton(stringResource(R.string.action_cancel), onDismiss, variant = HbButtonVariant.Secondary, size = HbButtonSize.Sm, modifier = Modifier.weight(1f))
            if (isEditing) {
                HbButton(stringResource(R.string.meal_plan_remove), onRemove, variant = HbButtonVariant.Danger, size = HbButtonSize.Sm, modifier = Modifier.weight(1f))
            }
            HbButton(
                stringResource(R.string.meal_plan_pick_confirm),
                onClick = {
                    // only persist a non-default portion count (keeps the common 1× case as null)
                    selectedRecipe?.let { r -> onConfirmRecipe(r.id, if (servings != r.servings) servings else null) }
                },
                variant = HbButtonVariant.Primary,
                size = HbButtonSize.Sm,
                icon = HbIcons.check,
                enabled = selectedId != null,
                modifier = Modifier.weight(1f),
            )
        },
    ) {
        // Always show the field — typing a name is also how you add a free-text dish (#293).
        HbTextField(value = query, onValueChange = { query = it }, placeholder = stringResource(R.string.meal_plan_pick_search))

        // "Use as dish" row: take the typed text directly, works even with zero recipes.
        if (typed.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(HbRadiusSm)
                    .background(Hb.accentSoft, HbRadiusSm)
                    .border(1.dp, Hb.accent, HbRadiusSm)
                    .clickable { onConfirmText(typed) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HbIcon(HbIcons.edit, size = 18.dp, tint = Hb.accent)
                Text(
                    "${stringResource(R.string.meal_plan_use_as_text)} $typed",
                    style = HbType.body,
                    color = Hb.ink,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (selectedId != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.meal_plan_servings), style = HbType.meta, color = Hb.ink2, modifier = Modifier.weight(1f))
                HbIconButton(HbIcons.minus, { servings = (servings - 1).coerceAtLeast(1) }, iconSize = 18.dp, contentDescription = stringResource(R.string.cd_decrease))
                Text("$servings", style = HbType.body.copy(fontWeight = FontWeight.SemiBold), color = Hb.ink, modifier = Modifier.width(28.dp), maxLines = 1)
                HbIconButton(HbIcons.plus, { servings += 1 }, iconSize = 18.dp, contentDescription = stringResource(R.string.cd_increase))
            }
        }

        when {
            // empty hint only until the user starts typing (then the "use as dish" row guides them)
            recipes.isEmpty() -> if (typed.isEmpty()) Text(stringResource(R.string.meal_plan_pick_empty), style = HbType.body, color = Hb.ink2)
            filtered.isEmpty() -> if (typed.isEmpty()) Text(stringResource(R.string.meal_plan_pick_no_match), style = HbType.body, color = Hb.ink2)
            else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                filtered.forEach { r ->
                    val selected = r.id == selectedId
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(HbRadiusSm)
                            .background(if (selected) Hb.accentSoft else Hb.surface, HbRadiusSm)
                            .border(1.dp, if (selected) Hb.accent else Hb.lineSoft, HbRadiusSm)
                            .clickable { select(r) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(r.title, style = HbType.body, color = Hb.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Format.recipeCategoryLabelRes(r.category)?.let {
                            Text(stringResource(it), style = HbType.small, color = Hb.ink3)
                        }
                        if (selected) HbIcon(HbIcons.check, size = 18.dp, tint = Hb.accent)
                    }
                }
            }
        }
    }
}

@Composable
private fun AddToShoppingSheet(
    state: MealPlanUiState,
    onAdd: (listId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val byId = remember(state.recipes) { state.recipes.associateBy { it.id } }
    // free-text entries (#293) have no recipe → contribute no ingredients
    val itemCount = state.entries.sumOf { e -> e.recipeId?.let { byId[it] }?.ingredients?.size ?: 0 }
    val dishCount = state.entries.size
    var listId by remember(state.shoppingLists) { mutableStateOf(state.shoppingLists.firstOrNull()?.id) }

    HbBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.meal_plan_add_to_shopping_title),
        footer = {
            HbButton(stringResource(R.string.action_cancel), onDismiss, variant = HbButtonVariant.Secondary, modifier = Modifier.weight(1f))
            HbButton(
                stringResource(R.string.meal_plan_add_confirm),
                onClick = { listId?.let(onAdd) },
                variant = HbButtonVariant.Primary,
                icon = HbIcons.cart,
                enabled = listId != null && itemCount > 0,
                modifier = Modifier.weight(1f),
            )
        },
    ) {
        if (state.shoppingLists.isEmpty()) {
            Text(stringResource(R.string.meal_plan_no_list), style = HbType.body, color = Hb.ink2)
        } else {
            Text(
                stringResource(R.string.meal_plan_shop_summary, itemCount, dishCount),
                style = HbType.body,
                color = Hb.ink2,
            )
            if (state.shoppingLists.size > 1) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.shoppingLists.forEach { list ->
                        val selected = list.id == listId
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(HbRadiusSm)
                                .background(if (selected) Hb.accentSoft else Hb.surface, HbRadiusSm)
                                .border(1.dp, if (selected) Hb.accent else Hb.lineSoft, HbRadiusSm)
                                .clickable { listId = list.id }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(list.name, style = HbType.body, color = Hb.ink, modifier = Modifier.weight(1f))
                            if (selected) HbIcon(HbIcons.check, size = 18.dp, tint = Hb.accent)
                        }
                    }
                }
            }
        }
    }
}

