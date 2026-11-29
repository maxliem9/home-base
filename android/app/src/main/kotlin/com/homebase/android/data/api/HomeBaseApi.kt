package com.homebase.android.data.api

import com.homebase.android.data.model.*
import okhttp3.MultipartBody
import okhttp3.ResponseBody
import retrofit2.http.*

interface HomeBaseApi {

    @POST("auth/login")
    suspend fun login(@Body request: LoginRequest): TokenResponse

    /** Build-Version des Backends (#626) — in den Einstellungen unter „Über" angezeigt. */
    @GET("version")
    suspend fun getVersion(): VersionResponse

    @GET("config")
    suspend fun getConfig(): AppConfigResponse

    @PUT("config")
    suspend fun updateConfig(@Body request: UpdateConfigRequest): AppConfigResponse

    @GET("config/digest")
    suspend fun getDigest(): DigestConfigResponse

    @PUT("config/digest")
    suspend fun updateDigest(@Body request: UpdateDigestRequest): DigestConfigResponse

    @GET("config/morning-digest")
    suspend fun getMorningDigest(): DigestConfigResponse

    @PUT("config/morning-digest")
    suspend fun updateMorningDigest(@Body request: UpdateDigestRequest): DigestConfigResponse

    @GET("config/recurring")
    suspend fun getRecurring(): RecurringConfigResponse

    // Body is just {time}, the same shape the GET returns — so RecurringConfigResponse doubles
    // as the request (matching the backend's UpdateRecurringRequest(time)).
    @PUT("config/recurring")
    suspend fun updateRecurring(@Body request: RecurringConfigResponse): RecurringConfigResponse

    @GET("config/done-window")
    suspend fun getDoneWindow(): DoneWindowConfigResponse

    // Body is just {days}, the same shape the GET returns — so DoneWindowConfigResponse doubles
    // as the request (matching the backend's UpdateDoneWindowRequest(days)).
    @PUT("config/done-window")
    suspend fun updateDoneWindow(@Body request: DoneWindowConfigResponse): DoneWindowConfigResponse

    // Per-user iCal-feed category selection (#427/#488): {sections, availableSections}. GET reads
    // the caller's selection (unset = all); PUT replaces it with a validated subset.
    @GET("config/calendar-feed")
    suspend fun getCalendarFeed(): CalendarFeedConfigResponse

    @PUT("config/calendar-feed")
    suspend fun updateCalendarFeed(@Body request: UpdateCalendarFeedRequest): CalendarFeedConfigResponse

    @GET("users")
    suspend fun getUsers(): List<UserDto>

    // #654: the change revokes all sessions and returns a fresh token for this device.
    @PUT("users/me/password")
    suspend fun changePassword(@Body request: ChangePasswordRequest): TokenResponse

    // "Überall abmelden" (#654): revokes every session of the signed-in user, incl. this one; 204.
    @POST("users/me/logout-all")
    suspend fun logoutAll()

    // Set the signed-in user's own avatar hue (#242); 204 No Content, the new colour shows on the
    // next GET /users (the household-visible roster the app reads hues from).
    @PUT("users/me/avatar-color")
    suspend fun setAvatarColor(@Body request: SetAvatarColorRequest)

    // --- Per-user preferences (#244) ---

    // The caller's prefs as a flat { key: value } map (empty when none). New keys surface here
    // without a model change. Used by the UI-theme picker (key `theme`).
    @GET("user-prefs")
    suspend fun getUserPrefs(): Map<String, String>

    // Upsert one pref ({ value }); returns the full updated map.
    @PUT("user-prefs/{key}")
    suspend fun updateUserPref(@Path("key") key: String, @Body request: UpdateUserPrefRequest): Map<String, String>

    // --- Todos ---

    // Optional server-side "Erledigt"-window (#591/#559): `doneSince=YYYY-MM-DD` drops DONE todos
    // completed before that day server-side (open todos always come back). Null = full history.
    @GET("todos")
    suspend fun getTodos(@Query("doneSince") doneSince: String? = null): List<TodoDto>

    @POST("todos")
    suspend fun createTodo(@Body request: CreateTodoRequest): TodoDto

    @PUT("todos/{id}")
    suspend fun updateTodo(@Path("id") id: String, @Body request: UpdateTodoRequest): TodoDto

    @DELETE("todos/{id}")
    suspend fun deleteTodo(@Path("id") id: String)

    // --- Todo lists ---

    @GET("todos/lists")
    suspend fun getTodoLists(): List<TodoListDto>

    @POST("todos/lists")
    suspend fun createTodoList(@Body request: CreateTodoListRequest): TodoListDto

    @PUT("todos/lists/{id}")
    suspend fun updateTodoList(@Path("id") id: String, @Body request: UpdateTodoListRequest): TodoListDto

    @DELETE("todos/lists/{id}")
    suspend fun deleteTodoList(@Path("id") id: String)

    // --- Subtasks (return the updated parent todo) ---

    @POST("todos/{id}/subtasks")
    suspend fun createSubtask(@Path("id") todoId: String, @Body request: CreateSubtaskRequest): TodoDto

    @PUT("todos/{id}/subtasks/{subtaskId}")
    suspend fun updateSubtask(
        @Path("id") todoId: String,
        @Path("subtaskId") subtaskId: String,
        @Body request: UpdateSubtaskRequest,
    ): TodoDto

    @DELETE("todos/{id}/subtasks/{subtaskId}")
    suspend fun deleteSubtask(@Path("id") todoId: String, @Path("subtaskId") subtaskId: String): TodoDto

    // --- Shopping items ---

    @GET("shopping")
    suspend fun getShoppingItems(): List<ShoppingItemDto>

    // listId (#412): scope the suggestions' resolved categories to a list's set (unknown → OTHER).
    @GET("shopping/suggestions")
    suspend fun getShoppingSuggestions(@Query("listId") listId: String? = null): List<ShoppingSuggestion>

    @POST("shopping")
    suspend fun createShoppingItem(@Body request: CreateShoppingItemRequest): ShoppingItemDto

    @POST("shopping/batch")
    suspend fun batchAddShoppingItems(@Body request: BatchAddShoppingRequest): BatchAddShoppingResponse

    @PUT("shopping/{id}")
    suspend fun updateShoppingItem(@Path("id") id: String, @Body request: UpdateShoppingItemRequest): ShoppingItemDto

    @DELETE("shopping/{id}")
    suspend fun deleteShoppingItem(@Path("id") id: String)

    // --- Shopping lists ---

    @GET("shopping/lists")
    suspend fun getShoppingLists(): List<ShoppingListDto>

    @POST("shopping/lists")
    suspend fun createShoppingList(@Body request: CreateShoppingListRequest): ShoppingListDto

    @PUT("shopping/lists/{id}")
    suspend fun updateShoppingList(@Path("id") id: String, @Body request: UpdateShoppingListRequest): ShoppingListDto

    @DELETE("shopping/lists/{id}")
    suspend fun deleteShoppingList(@Path("id") id: String)

    // --- Shopping templates (named standard lists, #215) ---

    @GET("shopping/templates")
    suspend fun getShoppingTemplates(): List<ShoppingTemplateDto>

    @POST("shopping/templates")
    suspend fun createShoppingTemplate(@Body request: CreateShoppingTemplateRequest): ShoppingTemplateDto

    @PUT("shopping/templates/{id}")
    suspend fun updateShoppingTemplate(@Path("id") id: String, @Body request: UpdateShoppingTemplateRequest): ShoppingTemplateDto

    @DELETE("shopping/templates/{id}")
    suspend fun deleteShoppingTemplate(@Path("id") id: String)

    // --- Shopping categories (editable catalog, #411; per-list scope #412) ---

    // listId (#412): the effective set for a list — its own categories (+ shared OTHER) if it opted in,
    // else the shared household catalog. Absent → the shared catalog (Settings uses this).
    @GET("shopping/categories")
    suspend fun getShoppingCategories(@Query("listId") listId: String? = null): List<ShoppingCategoryDto>

    // listId (#412): create the category in that list's own set instead of the shared catalog.
    @POST("shopping/categories")
    suspend fun createShoppingCategory(
        @Body request: CreateShoppingCategoryRequest,
        @Query("listId") listId: String? = null,
    ): ShoppingCategoryDto

    @PUT("shopping/categories/{key}")
    suspend fun updateShoppingCategory(@Path("key") key: String, @Body request: UpdateShoppingCategoryRequest): ShoppingCategoryDto

    @DELETE("shopping/categories/{key}")
    suspend fun deleteShoppingCategory(@Path("key") key: String)

    // --- Shopping category rules (auto-resolve dictionary, #411) ---
    // listId (#501): scope the dictionary to a list — an own-categories list has its own private rules,
    // a shared list (or no listId) the shared household ones.

    @GET("shopping/category-rules")
    suspend fun getShoppingCategoryRules(@Query("listId") listId: String? = null): List<ShoppingCategoryRuleDto>

    // Upsert by normalized displayName (no {id} path — the body carries the key).
    @PUT("shopping/category-rules")
    suspend fun upsertShoppingCategoryRule(@Body request: UpsertCategoryRuleRequest, @Query("listId") listId: String? = null): ShoppingCategoryRuleDto

    @DELETE("shopping/category-rules/{name}")
    suspend fun deleteShoppingCategoryRule(@Path("name") name: String, @Query("listId") listId: String? = null)

    // --- Notes ---

    @GET("notes")
    suspend fun getNotes(@Query("q") query: String? = null): List<NoteDto>

    @POST("notes")
    suspend fun createNote(@Body request: CreateNoteRequest): NoteDto

    @PUT("notes/{id}")
    suspend fun updateNote(@Path("id") id: String, @Body request: UpdateNoteRequest): NoteDto

    @DELETE("notes/{id}")
    suspend fun deleteNote(@Path("id") id: String)

    // upload / delete return the updated note with its images embedded
    @Multipart
    @POST("notes/{id}/images")
    suspend fun uploadNoteImage(@Path("id") id: String, @Part file: MultipartBody.Part): NoteDto

    @DELETE("notes/{id}/images/{imageId}")
    suspend fun deleteNoteImage(@Path("id") id: String, @Path("imageId") imageId: String): NoteDto

    // File attachments (#437). Upload/delete return the updated note with its attachments embedded.
    @Multipart
    @POST("notes/{id}/attachments")
    suspend fun uploadNoteAttachment(@Path("id") id: String, @Part file: MultipartBody.Part): NoteDto

    @DELETE("notes/{id}/attachments/{attachmentId}")
    suspend fun deleteNoteAttachment(
        @Path("id") id: String,
        @Path("attachmentId") attachmentId: String,
    ): NoteDto

    // Raw bytes of an attachment (the backend serves it with Content-Disposition: attachment, so the
    // client downloads to cache and opens it with the system viewer). Auth via `?token=` like images.
    @Streaming
    @GET("notes/{id}/attachments/{attachmentId}")
    suspend fun downloadNoteAttachment(
        @Path("id") id: String,
        @Path("attachmentId") attachmentId: String,
    ): ResponseBody

    // --- Time tracking ---

    @GET("time/projects")
    suspend fun getProjects(): List<ProjectDto>

    @POST("time/projects")
    suspend fun createProject(@Body request: CreateProjectRequest): ProjectDto

    @PUT("time/projects/{id}")
    suspend fun updateProject(@Path("id") id: String, @Body request: UpdateProjectRequest): ProjectDto

    @PATCH("time/projects/{id}/archive")
    suspend fun archiveProject(@Path("id") id: String, @Body request: ArchiveProjectRequest): ProjectDto

    @GET("time/entries")
    suspend fun getTimeEntries(
        @Query("project_id") projectId: String? = null,
        @Query("user_id") userId: String? = null,
        @Query("from") from: String? = null,
        @Query("to") to: String? = null,
    ): List<TimeEntryDto>

    @POST("time/entries/start")
    suspend fun startTimer(@Body request: StartTimerRequest): TimeEntryDto

    @POST("time/entries/stop")
    suspend fun stopTimer(@Body request: StopTimerRequest): TimeEntryDto

    @POST("time/entries")
    suspend fun createTimeEntry(@Body request: CreateTimeEntryRequest): TimeEntryDto

    @PUT("time/entries/{id}")
    suspend fun updateTimeEntry(@Path("id") id: String, @Body request: UpdateTimeEntryRequest): TimeEntryDto

    @DELETE("time/entries/{id}")
    suspend fun deleteTimeEntry(@Path("id") id: String)

    // Split an entry at a cut time (#66): part one keeps the id, part two is new (and keeps
    // running when the entry was running, #634).
    @POST("time/entries/{id}/split")
    suspend fun splitTimeEntry(@Path("id") id: String, @Body request: SplitTimeEntryRequest): SplitTimeEntryResponse

    // --- Wochensoll & Forecast (#31 / #55) ---

    @GET("time/forecast")
    suspend fun getTimeForecast(): TimeForecastDto

    // Absence/holiday work credits over an inclusive date range (#31) — both bounds
    // required (YYYY-MM-DD). The Projekt-Detail per-week list folds these in.
    @GET("time/credits")
    suspend fun getTimeCredits(
        @Query("from") from: String,
        @Query("to") to: String,
    ): List<TimeCreditDto>

    @GET("time/targets")
    suspend fun getWorkTargets(): List<WorkTargetDto>

    // Household-shared: either user may configure either person (userId = target person).
    @PUT("time/targets/{userId}/{projectId}")
    suspend fun upsertWorkTarget(
        @Path("userId") userId: String,
        @Path("projectId") projectId: String,
        @Body request: UpsertWorkTargetRequest,
    ): WorkTargetDto

    // Effective-dated Wochensoll periods (#31 follow-up): schedule a change from a date on.
    @POST("time/targets/{userId}/periods")
    suspend fun createTargetPeriod(
        @Path("userId") userId: String,
        @Body request: CreateTargetPeriodRequest,
    ): List<WorkTargetDto>

    @DELETE("time/targets/{userId}/periods/{validFrom}")
    suspend fun deleteTargetPeriod(
        @Path("userId") userId: String,
        @Path("validFrom") validFrom: String,
    )

    // CSV export of completed entries (text/csv, raw bytes); optional date-range + project filter.
    // `from`/`to` are ISO-8601 instants, `project_id` a UUID — same filters as the entry list.
    @GET("time/export.csv")
    suspend fun exportTimeCsv(
        @Query("from") from: String? = null,
        @Query("to") to: String? = null,
        @Query("project_id") projectId: String? = null,
    ): ResponseBody

    // --- Recipes ---

    @GET("recipes")
    suspend fun getRecipes(@Query("category") category: String? = null): List<RecipeDto>

    @GET("recipes/{id}")
    suspend fun getRecipe(@Path("id") id: String, @Query("servings") servings: Int? = null): RecipeDto

    @POST("recipes")
    suspend fun createRecipe(@Body request: CreateRecipeRequest): RecipeDto

    @PUT("recipes/{id}")
    suspend fun updateRecipe(@Path("id") id: String, @Body request: UpdateRecipeRequest): RecipeDto

    @DELETE("recipes/{id}")
    suspend fun deleteRecipe(@Path("id") id: String)

    // Import a recipe DRAFT from a URL (#460). Backend fetches + extracts; nothing is persisted.
    // 422 NO_RECIPE_DATA = page had no recipe data; 400 = rejected URL (private host, too large…).
    @POST("recipes/import")
    suspend fun importRecipe(@Body request: ImportRecipeRequest): RecipeDraftDto

    // set (replace) / delete the single cover image; both return the updated recipe
    @Multipart
    @POST("recipes/{id}/images")
    suspend fun uploadRecipeImage(@Path("id") id: String, @Part file: MultipartBody.Part): RecipeDto

    @DELETE("recipes/{id}/images/{imageId}")
    suspend fun deleteRecipeImage(@Path("id") id: String, @Path("imageId") imageId: String): RecipeDto

    // Markdown (format=md) or PDF (format=pdf) export of a single recipe; raw bytes.
    @GET("recipes/{id}/export")
    suspend fun exportRecipe(
        @Path("id") id: String,
        @Query("format") format: String,
        @Query("servings") servings: Int? = null,
    ): ResponseBody

    // --- Wochenplan / Essensplaner (#250) ---

    @GET("meal-plan")
    suspend fun getMealPlan(
        @Query("from") from: String,
        @Query("to") to: String,
    ): List<MealPlanEntryDto>

    @PUT("meal-plan/{date}/{slot}")
    suspend fun setMealSlot(
        @Path("date") date: String,
        @Path("slot") slot: String,
        @Body request: SetMealPlanRequest,
    ): MealPlanEntryDto

    @DELETE("meal-plan/{date}/{slot}")
    suspend fun deleteMealSlot(@Path("date") date: String, @Path("slot") slot: String)

    // --- Kalender-Events / Termine (#434) ---

    @GET("events")
    suspend fun getEvents(
        @Query("from") from: String,
        @Query("to") to: String,
    ): List<CalendarEventDto>

    // --- Abwesenheit / Familienkalender ---

    @GET("absence")
    suspend fun getAbsenceState(): AbsenceStateDto

    @POST("absence/entries")
    suspend fun setAbsence(@Body request: SetAbsenceRequest): AbsenceDto

    @POST("absence/entries/batch")
    suspend fun batchAbsence(@Body request: BatchAbsenceRequest)

    @DELETE("absence/entries")
    suspend fun clearAbsence(@Query("userId") userId: String, @Query("date") date: String)

    @POST("absence/parttime")
    suspend fun createPartTime(@Body request: CreatePartTimeRequest): PartTimeRuleDto

    @PUT("absence/parttime/{id}")
    suspend fun updatePartTime(@Path("id") id: String, @Body request: UpdatePartTimeRequest): PartTimeRuleDto

    @DELETE("absence/parttime/{id}")
    suspend fun deletePartTime(@Path("id") id: String)

    @POST("absence/kita")
    suspend fun createKita(@Body request: CreateKitaRequest): KitaClosureDto

    @POST("absence/kita/range")
    suspend fun createKitaRange(@Body request: CreateKitaRangeRequest)

    @PUT("absence/kita/{id}")
    suspend fun updateKita(@Path("id") id: String, @Body request: UpdateKitaRequest): KitaClosureDto

    @DELETE("absence/kita/{id}")
    suspend fun deleteKita(@Path("id") id: String)

    @POST("absence/holidays")
    suspend fun createCustomHoliday(@Body request: CreateCustomHolidayRequest): CustomHolidayDto

    @PUT("absence/holidays/{id}")
    suspend fun updateCustomHoliday(@Path("id") id: String, @Body request: UpdateCustomHolidayRequest): CustomHolidayDto

    @DELETE("absence/holidays/{id}")
    suspend fun deleteCustomHoliday(@Path("id") id: String)

    @PUT("absence/settings/{userId}/{year}")
    suspend fun updateAbsSettings(
        @Path("userId") userId: String,
        @Path("year") year: Int,
        @Body request: UpdateAbsSettingsRequest,
    ): AbsSettingsDto
}
