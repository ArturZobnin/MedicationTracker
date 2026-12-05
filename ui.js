
(async () => {
    "use strict";

    const storage = await openMedicationStorage();
    let appData = storage.data;
    let saving = false;
    const getPreferences = () => appData.preferences ?? DEFAULT_MEDICATION_PREFERENCES;

    async function commitChange(change, options) {
        if (saving) {
            throw new Error("Дождитесь завершения сохранения.");
        }

        saving = true;
        try {
            const nextData = structuredClone(appData);
            const result = change(nextData);
            await storage.save(nextData, options);
            appData = nextData;
            return result;
        } finally {
            saving = false;
        }
    }

    const dataImportForm = document.getElementById("dataImportForm");
    const dataImportFile = document.getElementById("dataImportFile");
    const dataImportStatus = document.getElementById("dataImportStatus");
    const dataImportButton = dataImportForm.querySelector('button[type="submit"]');
    const clearDatabaseButton = document.getElementById("clearDatabaseButton");
    const clearDatabaseStatus = document.getElementById("clearDatabaseStatus");
    const exportDataButton = document.getElementById("exportDataButton");
    const dataExportStatus = document.getElementById("dataExportStatus");
    const preferencesForm = document.getElementById("preferencesForm");
    const preferencesStatus = document.getElementById("preferencesStatus");
    const systemTheme = matchMedia("(prefers-color-scheme: dark)");
    const checkedReminders = new Set();
    let checkedReminderDay;
    let reminderRegistration;
    let reminderCheckRunning = false;
    let reminderTimer;

    function showSettingsStatus(element, message) {
        element.textContent = message;
        element.hidden = !message;
    }

    function applyTheme() {
        const theme = getPreferences().theme;
        const dark = theme === "dark" || (theme === "system" && systemTheme.matches);
        document.documentElement.dataset.theme = dark ? "dark" : "light";
        document.querySelector('meta[name="theme-color"]').content = dark ? "#151d18" : "#f4f7f5";
    }

    function applyPreferences() {
        const preferences = getPreferences();
        const fields = preferencesForm.elements;
        fields.theme.value = preferences.theme;
        fields.startPage.value = preferences.startPage;
        fields.historyDate.value = preferences.historyDate;
        fields.stockThreshold.value = preferences.stockThreshold;
        fields.remindersEnabled.checked = preferences.remindersEnabled;
        fields.reminderLead.value = preferences.reminderLead;
        applyTheme();
        clearInterval(reminderTimer);
        checkedReminders.clear();
        if (preferences.remindersEnabled && window.Notification?.permission === "granted") {
            reminderTimer = setInterval(checkReminders, 15000);
            void checkReminders();
        } else if (preferences.remindersEnabled) {
            showSettingsStatus(preferencesStatus, "Сохраните настройки, чтобы разрешить уведомления в этом браузере.");
        }
    }

    systemTheme.addEventListener("change", applyTheme);

    preferencesForm.addEventListener("submit", async event => {
        event.preventDefault();
        const fields = preferencesForm.elements;
        const button = preferencesForm.querySelector('button[type="submit"]');
        const preferences = {
            theme: fields.theme.value,
            startPage: fields.startPage.value,
            historyDate: fields.historyDate.value,
            stockThreshold: fields.stockThreshold.valueAsNumber,
            remindersEnabled: fields.remindersEnabled.checked,
            reminderLead: fields.reminderLead.valueAsNumber
        };
        button.disabled = true;
        try {
            validateMedicationPreferences(preferences);
            let message = "Настройки сохранены.";
            if (preferences.remindersEnabled) {
                let permission;
                if (window.Notification && navigator.serviceWorker) {
                    permission = Notification.permission === "default"
                        ? await Notification.requestPermission()
                        : Notification.permission;
                }
                if (permission !== "granted") {
                    preferences.remindersEnabled = false;
                    message += " Уведомления выключены. Разрешите их в настройках браузера.";
                } else {
                    await getReminderRegistration();
                }
            }
            const historyChanged = preferences.historyDate !== getPreferences().historyDate;
            await commitChange(data => { data.preferences = preferences; });
            if (historyChanged) historyDate.value = "";
            applyPreferences();
            showSettingsStatus(preferencesStatus, message);
        } catch (error) {
            showSettingsStatus(preferencesStatus, "Не удалось сохранить настройки. " + error.message);
        } finally {
            button.disabled = false;
        }
    });

    exportDataButton.addEventListener("click", async () => {
        exportDataButton.disabled = true;
        try {
            const data = await storage.read();
            const url = URL.createObjectURL(new Blob([JSON.stringify(data, null, 2)], { type: "application/json" }));
            const link = document.createElement("a");
            link.href = url;
            link.download = `medication-tracker-${localDateKey(new Date())}.json`;
            link.click();
            setTimeout(() => URL.revokeObjectURL(url), 1000);
            showSettingsStatus(dataExportStatus, "Резервная копия подготовлена.");
        } catch (error) {
            showSettingsStatus(dataExportStatus, "Не удалось скачать копию. " + error.message);
        } finally {
            exportDataButton.disabled = false;
        }
    });

    clearDatabaseButton.addEventListener("click", async () => {
        const confirmed = confirm(
            "Удалить из SQLite все препараты, расписания, историю приёмов, " +
            "складские операции и архив старых данных? Это действие нельзя отменить."
        );
        if (!confirmed) return;

        clearDatabaseButton.disabled = true;
        showSettingsStatus(clearDatabaseStatus, "Очистка базы…");
        try {
            await commitChange(data => Object.assign(data, createNewDataStructure()), { clearLegacy: true });
            renderInventory();
            renderToday();
            renderSchedule();
            clearDatabaseStatus.textContent = "База SQLite очищена.";
            showSettingsStatus(dataImportStatus, "");
        } catch (error) {
            clearDatabaseStatus.textContent = "Не удалось очистить базу. " + error.message;
        } finally {
            clearDatabaseButton.disabled = false;
        }
    });

    dataImportForm.addEventListener("submit", async event => {
        event.preventDefault();
        const file = dataImportFile.files[0];
        if (!file) return;

        dataImportButton.disabled = true;
        showSettingsStatus(dataImportStatus, "Импорт данных…");
        try {
            let imported;
            try {
                imported = JSON.parse(await file.text());
                const exportedSnapshot = imported?.data?.medicationAppDataV2;
                if (typeof exportedSnapshot === "string") {
                    imported = JSON.parse(exportedSnapshot);
                }
            } catch (error) {
                if (!(error instanceof SyntaxError)) throw error;
                throw new Error("Файл содержит некорректный JSON.");
            }

            validateNewDataStructure(imported);
            await commitChange(data => {
                if (data.inventory.length || data.schedules.length ||
                    Object.keys(data.medicationHistory).length || data.inventoryHistory.length) {
                    throw new Error("В базе уже есть записи. Импорт доступен для пустой базы.");
                }
                data.inventory = imported.inventory;
                data.schedules = imported.schedules;
                data.medicationHistory = imported.medicationHistory;
                data.inventoryHistory = imported.inventoryHistory;
                if (imported.preferences) data.preferences = imported.preferences;
            });

            if (imported.preferences) {
                historyDate.value = "";
                applyPreferences();
            }
            renderInventory();
            renderToday();
            renderSchedule();
            dataImportForm.reset();
            dataImportStatus.textContent = "Данные импортированы в SQLite.";
        } catch (error) {
            dataImportStatus.textContent = "Не удалось импортировать данные. " + error.message;
        } finally {
            dataImportButton.disabled = false;
        }
    });

    // Элементы сводки склада
    const stockTotal = document.getElementById("stockTotal");
    const stockLow = document.getElementById("stockLow");
    const stockEmpty = document.getElementById("stockEmpty");

    // Контейнер списка препаратов
    const inventoryMedicationList = document.getElementById(
        "inventoryMedicationList"
    );

  const archivedMedicationList = document.getElementById("archivedMedicationList");

  const inventoryHistoryList = document.getElementById("inventoryHistoryList");

  // Поля поиска в разделах склада
const inventorySearchInput =
    document.getElementById("inventorySearch");

const archiveSearchInput =
    document.getElementById("archiveSearch");

const inventoryHistorySearchInput =
    document.getElementById("inventoryHistorySearch");

// Получение поискового запроса
function getStockSearchValue(input) {
    return input.value.trim().toLocaleLowerCase("ru");
}

// Обновление состояния крестика
function updateStockSearchClear(input) {
    const wrapper = input.closest(".stock-search-wrapper");

    wrapper.classList.toggle(
        "has-value",
        input.value.length > 0
    );
}

// Подключение поиска и очистки
[
    inventorySearchInput,
    archiveSearchInput,
    inventoryHistorySearchInput
].forEach(input => {
    input.addEventListener("input", () => {
        updateStockSearchClear(input);
        renderInventory();
    });

    const clearButton = document.querySelector(
        `[data-search-clear="${input.id}"]`
    );

    clearButton.addEventListener("click", () => {
        input.value = "";
        updateStockSearchClear(input);
        renderInventory();
        input.focus();
    });
});

  const todayMedicationList = document.getElementById("todayMedicationList");

  const scheduleMedicationList = document.getElementById("scheduleMedicationList");
const medicationScheduleModal = document.getElementById("medicationScheduleModal");
const medicationScheduleFormContent = document.getElementById("medicationScheduleFormContent");

  // Состояние недельного календаря
let selectedScheduleDate = new Date();
let scheduleWeekStart = new Date();

function normalizeScheduleDate(date) {
    const normalized = new Date(date);
    normalized.setHours(0, 0, 0, 0);
    return normalized;
}

function getScheduleWeekStart(date) {
    const normalized = normalizeScheduleDate(date);
    const day = normalized.getDay();

    // Понедельник — начало недели
    const difference = day === 0 ? -6 : 1 - day;

    normalized.setDate(normalized.getDate() + difference);

    return normalized;
}

selectedScheduleDate = normalizeScheduleDate(new Date());
scheduleWeekStart = getScheduleWeekStart(selectedScheduleDate);

    // Обновление сводки склада
    function renderInventorySummary() {
        const summary = getInventorySummary(appData);

        stockTotal.textContent = summary.total;
        stockLow.textContent = summary.low;
        stockEmpty.textContent = summary.empty;
    }

  function createInventoryHistoryCard(operation) {
    const card = document.createElement("div");
    card.className = "inventory-card";

    const medication = appData.inventory.find(
        item => item.id === operation.medicationId
    );

    const header = document.createElement("div");
    header.className = "inventory-card-header";

    const name = document.createElement("h3");
    name.className = "inventory-card-name";
    name.textContent = medication
        ? medication.name
        : "Препарат удалён";

    const type = document.createElement("span");
    type.className = "inventory-card-status";

    const operationTypes = {
        initial: "Начальный остаток",
        replenishment: "Пополнение",
        manual_adjustment: "Корректировка",
        intake: "Приём препарата",
        intake_undo: "Отмена приёма"
    };

    type.textContent = operationTypes[operation.type]
        || "Операция";

    header.append(name, type);

    const quantity = document.createElement("div");
    quantity.className = "inventory-card-stock";

    if (operation.type === "manual_adjustment") {
        const sign = operation.direction === "increase"
            ? "+"
            : "-";

        quantity.textContent =
            `${sign}${operation.quantity} ${medication?.unit || ""}`;
    } else {
        quantity.textContent =
            `${operation.quantity} ${medication?.unit || ""}`;
    }

    const reason = document.createElement("div");
    reason.className = "inventory-card-details";
    reason.textContent = operation.reason || "Причина не указана";

    const date = document.createElement("div");
    date.className = "inventory-card-details";

    date.textContent = new Date(operation.createdAt)
        .toLocaleString("ru-RU");

    card.append(header, quantity, reason, date);

    return card;
  }

    // Создание карточки складского препарата
    function createInventoryCard(medication) {
    const card = document.createElement("div");
    card.className = "inventory-card";

    const status = getInventoryStockStatus(medication);

    const statusLabels = {
        normal: "В наличии",
        low: "Мало",
        empty: "Закончилось"
    };

    const header = document.createElement("div");
    header.className = "inventory-card-header";

    const name = document.createElement("h3");
    name.className = "inventory-card-name";
    name.textContent = medication.name;

    const statusElement = document.createElement("span");
    statusElement.className = "inventory-card-status";

    if (status === "low") {
        statusElement.classList.add("low");
    }

    if (status === "empty") {
        statusElement.classList.add("empty");
    }

    statusElement.textContent = statusLabels[status];

    header.append(name, statusElement);

    const details = document.createElement("div");
    details.className = "inventory-card-details";
    details.textContent = medication.form;

    const stock = document.createElement("div");
    stock.className = "inventory-card-stock";

    if (status === "low") {
        stock.classList.add("low");
    }

    if (status === "empty") {
        stock.classList.add("empty");
    }

    stock.textContent =
        `Остаток: ${medication.quantity} ${medication.unit}`;

    const actions = document.createElement("div");
    actions.className = "inventory-card-actions";

    const replenishButton = document.createElement("button");
    replenishButton.type = "button";
    replenishButton.textContent = "Пополнить";

    replenishButton.addEventListener("click", () => {
        openReplenishmentForm(medication.id);
    });

    const adjustmentButton = document.createElement("button");
adjustmentButton.type = "button";
adjustmentButton.textContent = "Корректировка";

adjustmentButton.addEventListener("click", () => {
    openAdjustmentForm(medication.id);
});

const editButton = document.createElement("button");
editButton.type = "button";
editButton.textContent = "Редактировать";

editButton.addEventListener("click", () => {
    openEditInventoryMedicationForm(medication.id);
});

const archiveButton = document.createElement("button");
archiveButton.type = "button";
archiveButton.textContent = "В архив";

archiveButton.addEventListener("click", async () => {
    const confirmed = confirm(
        `Убрать препарат "${medication.name}" со склада? Если у него есть история или связанные расписания, он будет архивирован. Иначе будет удалён.`
    );

    if (!confirmed) {
        return;
    }

    try {
        const result = await commitChange(data => deleteInventoryMedication(
            data,
            medication.id
        ));
        renderInventory();

        if (result.action === "archived") {
            alert("Препарат перемещён в архив.");
        } else {
            alert("Препарат удалён со склада.");
        }
    } catch (error) {
        alert("Не удалось убрать препарат: " + error.message);
    }
});

actions.append(
    replenishButton,
    adjustmentButton,
    editButton,
    archiveButton
);
    card.append(header, details, stock, actions);

    return card;
}

function createArchivedInventoryCard(medication) {
    const card = document.createElement("div");
    card.className = "inventory-card";

    const header = document.createElement("div");
    header.className = "inventory-card-header";

    const name = document.createElement("h3");
    name.className = "inventory-card-name";
    name.textContent = medication.name;

    const archivedStatus = document.createElement("span");
    archivedStatus.className = "inventory-card-status";
    archivedStatus.textContent = "В архиве";

    header.append(name, archivedStatus);

    const details = document.createElement("div");
    details.className = "inventory-card-details";
    details.textContent = medication.form;

    const stock = document.createElement("div");
    stock.className = "inventory-card-stock";
    stock.textContent = `Остаток: ${medication.quantity} ${medication.unit}`;

    const actions = document.createElement("div");
    actions.className = "inventory-card-actions";

    const restoreButton = document.createElement("button");
    restoreButton.type = "button";
    restoreButton.textContent = "Восстановить";

    restoreButton.addEventListener("click", async () => {
        const confirmed = confirm(
            `Восстановить препарат "${medication.name}"?`
        );

        if (!confirmed) {
            return;
        }

        try {
            await commitChange(data => restoreInventoryMedication(data, medication.id));
            renderInventory();
            alert("Препарат восстановлен.");
        } catch (error) {
            alert("Не удалось восстановить препарат: " + error.message);
        }
    });

    actions.append(restoreButton);
    card.append(header, details, stock, actions);

    return card;
}

  function renderInventoryHistory() {
    inventoryHistoryList.replaceChildren();

    const historyQuery = getStockSearchValue(
    inventoryHistorySearchInput
);

const operations = [...appData.inventoryHistory]
    .sort(
        (a, b) => new Date(b.createdAt) - new Date(a.createdAt)
    )
    .filter(operation => {
        if (!historyQuery) return true;

        const medication = appData.inventory.find(
            item => item.id === operation.medicationId
        );

        const medicationName = medication
            ? medication.name
            : "Препарат удалён";

        return medicationName
            .toLocaleLowerCase("ru")
            .includes(historyQuery);
    });

    if (operations.length === 0) {
        const emptyMessage = document.createElement("div");
        emptyMessage.className = "placeholder-card";
        emptyMessage.textContent = historyQuery
    ? "По вашему запросу ничего не найдено."
    : "История операций пока пуста.";
        inventoryHistoryList.append(emptyMessage);
        return;
    }

    operations.forEach(operation => {
        inventoryHistoryList.append(
            createInventoryHistoryCard(operation)
        );
    });
  }

    // Отображение списка складских препаратов
    function renderInventory() {
    const inventoryQuery = getStockSearchValue(inventorySearchInput);
const archiveQuery = getStockSearchValue(archiveSearchInput);

const medications = getActiveInventoryMedications(appData)
    .filter(medication =>
        medication.name.toLocaleLowerCase("ru").includes(inventoryQuery)
    );

const archivedMedications = getArchivedInventoryMedications(appData)
    .filter(medication =>
        medication.name.toLocaleLowerCase("ru").includes(archiveQuery)
    );
    inventoryMedicationList.replaceChildren();
    archivedMedicationList.replaceChildren();

    if (medications.length === 0) {
        const emptyMessage = document.createElement("div");
        emptyMessage.className = "placeholder-card";
        emptyMessage.textContent = inventoryQuery
    ? "Препараты не найдены."
    : "Склад пока пуст. Добавьте первый препарат.";
        inventoryMedicationList.append(emptyMessage);
    } else {
        medications.forEach(medication => {
            inventoryMedicationList.append(
                createInventoryCard(medication)
            );
        });
    }

    if (archivedMedications.length === 0) {
        const emptyMessage = document.createElement("div");
        emptyMessage.className = "placeholder-card";
        emptyMessage.textContent = archiveQuery
    ? "Препараты не найдены."
    : "Архив пуст.";
        archivedMedicationList.append(emptyMessage);
    } else {
        archivedMedications.forEach(medication => {
            archivedMedicationList.append(
                createArchivedInventoryCard(medication)
            );
        });
    }

    renderInventorySummary();
    renderInventoryHistory();
}

  // Открытие формы создания расписания
function openMedicationScheduleForm(scheduleId = null) {
    medicationScheduleFormContent.replaceChildren();

    const existingSchedule = scheduleId
        ? appData.schedules.find(item => item.id === scheduleId)
        : null;

    if (scheduleId && (!existingSchedule || !existingSchedule.active)) {
        const message = document.createElement("div");
        message.className = "placeholder-card";
        message.textContent =
            "Не удалось найти активное расписание для редактирования.";

        medicationScheduleFormContent.append(message);
        medicationScheduleModal.classList.add("active");
        return;
    }

    const medications = getActiveInventoryMedications(appData);
    if (medications.length === 0) {
        const message = document.createElement("div");
        message.className = "placeholder-card";
        message.textContent =
            "Сначала добавьте препарат на склад, чтобы создать расписание.";

        medicationScheduleFormContent.append(message);
} else {
    medicationScheduleFormContent.innerHTML = `
<form id="medicationScheduleForm">

    <h3 class="schedule-form-title">
        ${existingSchedule ? "Редактировать расписание" : "Новое расписание"}
    </h3>
            <label for="scheduleMedicationId">
                Препарат
            </label>
            <select id="scheduleMedicationId" required>
                <option value="">Выберите препарат</option>
            </select>

            <label for="scheduleDosage">
                Дозировка
            </label>
            <input
                id="scheduleDosage"
                type="text"
                placeholder="Например: 1 таблетка"
                required
            >

            <label for="scheduleQuantity">
                Количество на один приём
            </label>
            <input
                id="scheduleQuantity"
                type="number"
                min="0.000001"
                step="any"
                value="1"
                required
            >

                       <div id="scheduleQuantityUnit"></div>

            <div class="schedule-course-dates">

                <label for="scheduleStartDate">
                    Дата начала курса
                </label>
                <input
                    id="scheduleStartDate"
                    type="date"
                    required
                >

                <label for="scheduleEndDate">
                    Дата окончания курса (необязательно)
                </label>
                <input
                    id="scheduleEndDate"
                    type="date"
                >

            </div>

            <label>Дни приёма</label>

<div class="days-selector">

    <label class="day-option">
        <input type="checkbox" name="scheduleDay" value="1">
        <span>Пн</span>
    </label>

    <label class="day-option">
        <input type="checkbox" name="scheduleDay" value="2">
        <span>Вт</span>
    </label>

    <label class="day-option">
        <input type="checkbox" name="scheduleDay" value="3">
        <span>Ср</span>
    </label>

    <label class="day-option">
        <input type="checkbox" name="scheduleDay" value="4">
        <span>Чт</span>
    </label>

    <label class="day-option">
        <input type="checkbox" name="scheduleDay" value="5">
        <span>Пт</span>
    </label>

    <label class="day-option">
        <input type="checkbox" name="scheduleDay" value="6">
        <span>Сб</span>
    </label>

    <label class="day-option">
        <input type="checkbox" name="scheduleDay" value="7">
        <span>Вс</span>
    </label>

</div>


            <label>Время приёма</label>

<div id="scheduleTimesContainer">
    <div class="schedule-time-row">
        <input
            type="time"
            class="schedule-time-input"
            value="09:00"
            required
        >
    </div>
</div>

<button
    type="button"
    id="addScheduleTimeButton"
>
    + Добавить время
</button>

<button type="submit" class="add-button">
    ${existingSchedule ? "Сохранить изменения" : "Создать расписание"}
</button>

        </form>
    `;

          const scheduleForm = document.getElementById(
        "medicationScheduleForm"
    );

    if (existingSchedule) {
        scheduleForm.dataset.scheduleId = existingSchedule.id;
    }

    // Настройка дат курса лечения

    const startDateInput = document.getElementById(
        "scheduleStartDate"
    );

    const endDateInput = document.getElementById(
        "scheduleEndDate"
    );

    const today = new Date();

    const localToday = [
        today.getFullYear(),
        String(today.getMonth() + 1).padStart(2, "0"),
        String(today.getDate()).padStart(2, "0")
    ].join("-");

    startDateInput.value = localToday;
    endDateInput.min = localToday;

    startDateInput.addEventListener("change", () => {
        endDateInput.min = startDateInput.value;

        if (
            endDateInput.value &&
            endDateInput.value < startDateInput.value
        ) {
            endDateInput.value = "";
        }
    });

    const medicationSelect = document.getElementById(
        "scheduleMedicationId"
    );

    medications.forEach(medication => {
        medicationSelect.add(
            new Option(medication.name, medication.id)
        );
    });

     // Заполнение основных полей при редактировании
if (existingSchedule) {
    medicationSelect.value = existingSchedule.medicationId;

    document.getElementById("scheduleDosage").value =
        existingSchedule.dosage;

    document.getElementById("scheduleQuantity").value =
        existingSchedule.quantityPerIntake;

    const startDateInput = document.getElementById(
        "scheduleStartDate"
    );

    const endDateInput = document.getElementById(
        "scheduleEndDate"
    );

    startDateInput.value =
        existingSchedule.startDate || localToday;

    endDateInput.value =
        existingSchedule.endDate || "";

    endDateInput.min = startDateInput.value;

    document.querySelectorAll(
        'input[name="scheduleDay"]'
    ).forEach(input => {
        input.checked = existingSchedule.days.includes(
            Number(input.value)
        );
    });
}
      const quantityInput = document.getElementById("scheduleQuantity");
const quantityUnit = document.getElementById("scheduleQuantityUnit");


function updateScheduleQuantitySettings(resetQuantity = false) {
    const medication = medications.find(
        item => item.id === medicationSelect.value
    );

    if (!medication) {
        quantityUnit.textContent = "";
        quantityInput.step = "any";
        quantityInput.min = "0.000001";
        return;
    }

    quantityUnit.textContent = `Единица измерения: ${medication.unit}`;

    if (medication.trackingMode === "precise") {
        quantityInput.step = "any";
        quantityInput.min = "0.000001";
    } else {
        quantityInput.step = "1";
        quantityInput.min = "1";

        if (resetQuantity) {
            quantityInput.value = "1";
        }
    }
}


medicationSelect.addEventListener(
    "change",
    () => updateScheduleQuantitySettings(true)
);

updateScheduleQuantitySettings();

      const timesContainer = document.getElementById(
    "scheduleTimesContainer"
);

const addTimeButton = document.getElementById(
    "addScheduleTimeButton"
);

      // Восстановление временных слотов при редактировании
if (existingSchedule) {
    timesContainer.replaceChildren();

    existingSchedule.times.forEach(timeEntry => {
        const row = document.createElement("div");
        row.className = "schedule-time-row";

        const timeInput = document.createElement("input");
        timeInput.type = "time";
        timeInput.className = "schedule-time-input";
        timeInput.value = timeEntry.time;
        timeInput.required = true;

        const removeButton = document.createElement("button");
        removeButton.type = "button";
        removeButton.textContent = "Удалить";

        removeButton.addEventListener("click", () => {
            if (timesContainer.children.length <= 1) {
                alert("В расписании должно остаться хотя бы одно время.");
                return;
            }

            row.remove();
        });

        row.append(timeInput, removeButton);
        timesContainer.append(row);
    });
}

addTimeButton.addEventListener("click", () => {
    const row = document.createElement("div");
    row.className = "schedule-time-row";

    const timeInput = document.createElement("input");
    timeInput.type = "time";
    timeInput.className = "schedule-time-input";
    timeInput.value = "12:00";
    timeInput.required = true;

    const removeButton = document.createElement("button");
    removeButton.type = "button";
    removeButton.textContent = "Удалить";

    removeButton.addEventListener("click", () => {
        row.remove();
    });

    row.append(timeInput, removeButton);
    timesContainer.append(row);
});
}

    medicationScheduleModal.classList.add("active");
}

// Закрытие формы создания расписания
function closeMedicationScheduleForm() {
    medicationScheduleModal.classList.remove("active");
}

// Экспорт функций для HTML onclick
window.openMedicationScheduleForm = openMedicationScheduleForm;
window.closeMedicationScheduleForm = closeMedicationScheduleForm;

    const intakeStatusLabels = {
        pending: "Ожидает приёма",
        taken: "Принято",
        undone: "Приём отменён"
    };

    function createIntakeCard(event, statusLabel) {
        const card = document.createElement("div");
        card.className = "inventory-card";

        const header = document.createElement("div");
        header.className = "inventory-card-header";

        const name = document.createElement("h3");
        name.className = "inventory-card-name";
        name.textContent = event.medicationName;

        const status = document.createElement("span");
        status.className = "inventory-card-status";

        status.textContent = statusLabel;

        header.append(name, status);

        const time = document.createElement("div");
        time.className = "inventory-card-stock";
        time.textContent = event.time;

        const details = document.createElement("div");
        details.className = "inventory-card-details";
        details.textContent =
            `${event.medicationForm} · ${event.dosage}`;

        const quantity = document.createElement("div");
        quantity.className = "inventory-card-details";
        quantity.textContent =
            `Количество на приём: ${event.quantityPerIntake} ${event.unit}`;

        card.append(header, time, details, quantity);
        return card;
    }

    function createTodayMedicationCard(event) {
        const card = createIntakeCard(event, intakeStatusLabels[event.status]);
        const actions = document.createElement("div");
        actions.className = "inventory-card-actions";

        if (event.status === "pending") {
            const confirmButton = document.createElement("button");
            confirmButton.type = "button";
            confirmButton.textContent = "Принять";
            confirmButton.className = "taken-button";

            confirmButton.addEventListener("click", async () => {
                try {
                    await commitChange(data => confirmMedicationIntake(data, event));
                    renderToday();
                    renderInventory();

                    alert("Приём подтверждён.");
                } catch (error) {
                    alert(error.message);
                }
            });

            actions.append(confirmButton);
        }

        if (event.status === "taken") {
            const undoButton = document.createElement("button");
            undoButton.type = "button";
            undoButton.textContent = "Отменить приём";
            undoButton.className = "taken-button done";

            undoButton.addEventListener("click", async () => {
                try {
                    await commitChange(data => undoMedicationIntake(data, event.id));
                    renderToday();
                    renderInventory();

                    alert("Подтверждение приёма отменено.");
                } catch (error) {
                    alert(error.message);
                }
            });

            actions.append(undoButton);
        }

        if (actions.children.length > 0) {
            card.append(actions);
        }

        return card;
    }


    // Отображение приёмов на сегодня
    function renderToday() {

          // Обновление прогресса приёма лекарств
    const dailySummary = getDailyIntakeSummary(
        appData,
        new Date()
    );

    const progressNumbers = document.getElementById(
        "progressNumbers"
    );

    const progressFill = document.getElementById(
        "progressFill"
    );

    if (progressNumbers) {
        progressNumbers.textContent =
            `${dailySummary.taken} из ${dailySummary.total}`;
    }

    if (progressFill) {
        progressFill.style.width =
            `${dailySummary.completionPercentage}%`;
    }
        todayMedicationList.replaceChildren();

        const today = new Date();

        const events = getMedicationIntakeEventsWithStatus(
            appData,
            today
        );

        if (events.length === 0) {
            const emptyMessage = document.createElement("div");
            emptyMessage.className = "placeholder-card";
            emptyMessage.textContent =
                "На сегодня приёмов нет.";

            todayMedicationList.append(emptyMessage);
            return;
        }

        events.forEach(event => {
            todayMedicationList.append(
                createTodayMedicationCard(event)
            );
        });
    }



  
    const historyDate = document.getElementById("historyDate");
    const historyList = document.getElementById("historyMedicationList");
    const historyProgressNumbers = document.getElementById("historyProgressNumbers");
    const historyProgressFill = document.getElementById("historyProgressFill");
    const historyTimestampFormat = new Intl.DateTimeFormat("ru-RU", {
        dateStyle: "short",
        timeStyle: "short"
    });

    function localDateKey(date) {
        const month = String(date.getMonth() + 1).padStart(2, "0");
        const day = String(date.getDate()).padStart(2, "0");
        return `${date.getFullYear()}-${month}-${day}`;
    }

    async function getReminderRegistration() {
        if (!reminderRegistration) {
            await navigator.serviceWorker.register("reminder-worker.js");
            reminderRegistration = await navigator.serviceWorker.ready;
        }
        return reminderRegistration;
    }

    function getDueReminders(data, now) {
        const lead = data.preferences.reminderLead * 60000;
        const due = [];
        for (const offset of [-1, 0, 1]) {
            const day = new Date(now.getFullYear(), now.getMonth(), now.getDate() + offset);
            for (const event of getMedicationIntakeEventsWithStatus(data, day)) {
                const reminderAt = new Date(`${event.date}T${event.time}:00`).getTime() - lead;
                const elapsed = now.getTime() - reminderAt;
                if (event.status === "pending" && elapsed >= 0 && elapsed < 5 * 60000) due.push(event);
            }
        }
        return due;
    }

    async function checkReminders() {
        if (reminderCheckRunning || !getPreferences().remindersEnabled ||
            window.Notification?.permission !== "granted") return;
        const now = new Date();
        const today = localDateKey(now);
        if (checkedReminderDay !== today) {
            checkedReminderDay = today;
            checkedReminders.clear();
        }
        const due = getDueReminders(appData, now).filter(event => !checkedReminders.has(event.id));
        if (!due.length) return;
        reminderCheckRunning = true;
        try {
            const registration = await getReminderRegistration();
            await storage.sendReminders(data => getDueReminders(data, new Date()), event =>
                registration.showNotification("Напоминание о приёме", {
                    body: `${event.medicationName} · ${event.time}`,
                    tag: event.id
                })
            );
            for (const event of due) checkedReminders.add(event.id);
        } catch (error) {
            showSettingsStatus(preferencesStatus, "Не удалось показать напоминание. " + error.message);
        } finally {
            reminderCheckRunning = false;
        }
    }

    window.addEventListener("focus", checkReminders);
    document.addEventListener("visibilitychange", () => {
        if (!document.hidden) void checkReminders();
    });

    function appendHistoryTimestamp(card, label, timestamp) {
        const line = document.createElement("div");
        line.className = "inventory-card-details";
        const time = document.createElement("time");
        time.dateTime = timestamp;
        time.textContent = historyTimestampFormat.format(new Date(timestamp));
        line.append(label + " ", time);
        card.append(line);
    }

    function renderMedicationHistory() {
        const dateKey = historyDate.value;
        const events = new Map();
        if (dateKey) {
            const date = new Date(dateKey + "T12:00:00");
            for (const event of getScheduledIntakeEvents(appData, date)) {
                events.set(event.id, { ...event, status: "pending" });
            }
            for (const record of getMedicationIntakeHistoryByDate(appData, date)) {
                const medication = record.medicationSnapshot;
                events.set(record.eventId, {
                    time: record.scheduledTime,
                    medicationName: medication.name,
                    medicationForm: medication.form,
                    dosage: medication.dosage,
                    quantityPerIntake: medication.quantity,
                    unit: medication.unit,
                    status: record.status,
                    takenAt: record.takenAt,
                    undoneAt: record.undoneAt
                });
            }
        }

        const entries = [...events.values()].sort((a, b) => a.time.localeCompare(b.time));
        const taken = entries.filter(entry => entry.status === "taken").length;
        const progress = entries.length ? Math.round(taken / entries.length * 100) : 0;
        historyProgressNumbers.textContent = `${taken} из ${entries.length}`;
        historyProgressFill.style.width = `${progress}%`;
        historyProgressFill.parentElement.setAttribute("aria-valuenow", progress);
        historyProgressFill.parentElement.setAttribute("aria-valuetext", historyProgressNumbers.textContent);
        historyList.replaceChildren();

        if (!entries.length) {
            const empty = document.createElement("div");
            empty.className = "placeholder-card";
            empty.textContent = dateKey ? "На выбранную дату приёмов нет." : "Выбери дату.";
            historyList.append(empty);
            return;
        }

        const pendingLabel = dateKey < localDateKey(new Date()) ? "Нет отметки" : "Запланировано";
        for (const entry of entries) {
            const label = entry.status === "pending" ? pendingLabel : intakeStatusLabels[entry.status];
            const card = createIntakeCard(entry, label);
            if (entry.takenAt) appendHistoryTimestamp(card, "Подтверждено", entry.takenAt);
            if (entry.undoneAt) appendHistoryTimestamp(card, "Отменено", entry.undoneAt);
            historyList.append(card);
        }
    }

    historyDate.addEventListener("change", renderMedicationHistory);

    // Открытие формы добавления препарата
    function openInventoryMedicationForm() {
        const modal = document.getElementById(
            "inventoryMedicationModal"
        );

        const form = document.getElementById(
            "inventoryMedicationForm"
        );

        form.reset();

        document.getElementById(
            "inventoryMedicationQuantity"
        ).value = "0";

        document.getElementById(
            "inventoryWarningThreshold"
        ).value = getPreferences().stockThreshold;

        modal.classList.add("active");
    }

    // Закрытие формы добавления препарата
    function closeInventoryMedicationForm() {
        const modal = document.getElementById(
            "inventoryMedicationModal"
        );

        modal.classList.remove("active");
    }

  function openReplenishmentForm(medicationId) {
    const medication = appData.inventory.find(
        item => item.id === medicationId
    );

    if (!medication) {
        alert("Препарат не найден.");
        return;
    }

    const form = document.getElementById("replenishmentForm");

    form.reset();

    document.getElementById(
        "replenishmentMedicationId"
    ).value = medication.id;

    document.getElementById(
        "replenishmentMedicationName"
    ).value = medication.name;

    const quantityInput = document.getElementById(
        "replenishmentQuantity"
    );

    if (medication.trackingMode === "precise") {
        quantityInput.step = "any";
        quantityInput.min = "0.000001";
    } else {
        quantityInput.step = "1";
        quantityInput.min = "1";
    }

    document.getElementById(
        "replenishmentModal"
    ).classList.add("active");
  }

  function openAdjustmentForm(medicationId) {
    const medication = appData.inventory.find(
        item => item.id === medicationId
    );

    if (!medication) {
        alert("Препарат не найден.");
        return;
    }

    const form = document.getElementById("adjustmentForm");
    form.reset();

    document.getElementById("adjustmentMedicationId").value = medication.id;
    document.getElementById("adjustmentMedicationName").value = medication.name;

    const quantityInput = document.getElementById("adjustmentQuantity");

    if (medication.trackingMode === "precise") {
        quantityInput.step = "any";
        quantityInput.min = "0.000001";
    } else {
        quantityInput.step = "1";
        quantityInput.min = "1";
    }

    document.getElementById("adjustmentModal").classList.add("active");
  }

  function openEditInventoryMedicationForm(medicationId) {
    const medication = appData.inventory.find(
        item => item.id === medicationId
    );

    if (!medication) {
        alert("Препарат не найден.");
        return;
    }

    const form = document.getElementById("editInventoryMedicationForm");
    form.reset();

    document.getElementById("editInventoryMedicationId").value = medication.id;
    document.getElementById("editInventoryMedicationName").value = medication.name;
    document.getElementById("editInventoryWarningThreshold").value = medication.warningThreshold;

    const thresholdInput = document.getElementById("editInventoryWarningThreshold");

    thresholdInput.step = medication.trackingMode === "precise"
        ? "any"
        : "1";

    document.getElementById("editInventoryMedicationModal").classList.add("active");
  }

  function closeAdjustmentForm() {
    document.getElementById("adjustmentModal").classList.remove("active");
  }

  function closeEditInventoryMedicationForm() {
    document
        .getElementById("editInventoryMedicationModal")
        .classList.remove("active");
  }

  function closeReplenishmentForm() {
    document.getElementById(
        "replenishmentModal"
    ).classList.remove("active");
  }

    // Делаем функции доступными для HTML onclick
    window.openInventoryMedicationForm =
        openInventoryMedicationForm;

    window.closeInventoryMedicationForm =
        closeInventoryMedicationForm;

  window.closeReplenishmentForm = closeReplenishmentForm;

  window.closeAdjustmentForm = closeAdjustmentForm;

  window.closeEditInventoryMedicationForm = closeEditInventoryMedicationForm;

    // Обработка добавления нового препарата
    const inventoryMedicationForm = document.getElementById(
        "inventoryMedicationForm"
    );

    inventoryMedicationForm.addEventListener("submit", async event => {
        event.preventDefault();

        try {
            const medication = {
                name: document.getElementById(
                    "inventoryMedicationName"
                ).value,

                form: document.getElementById(
                    "inventoryMedicationFormType"
                ).value,

                trackingMode: document.getElementById(
                    "inventoryTrackingMode"
                ).value,

                quantity: Number(document.getElementById(
                    "inventoryMedicationQuantity"
                ).value),

                unit: document.getElementById(
                    "inventoryMedicationUnit"
                ).value,

                warningThreshold: Number(document.getElementById(
                    "inventoryWarningThreshold"
                ).value)
            };

            await commitChange(data => addInventoryMedicationWithInitialStock(
                data,
                medication
            ));

            closeInventoryMedicationForm();
            renderInventory();

            inventoryMedicationForm.reset();

            alert("Препарат успешно добавлен!");

        } catch (error) {
            alert("Не удалось добавить препарат: " + error.message);
        }
    });

  const replenishmentForm = document.getElementById(
    "replenishmentForm"
);

replenishmentForm.addEventListener("submit", async event => {
    event.preventDefault();

    try {
        const medicationId = document.getElementById(
            "replenishmentMedicationId"
        ).value;

        const quantity = Number(
            document.getElementById(
                "replenishmentQuantity"
            ).value
        );

        const reason = document.getElementById(
            "replenishmentReason"
        ).value.trim();

        if (!Number.isFinite(quantity) || quantity <= 0) {
            alert("Укажи корректное количество пополнения.");
            return;
        }

        if (!reason) {
            alert("Укажи причину пополнения.");
            return;
        }

        await commitChange(data => replenishInventoryMedication(
            data,
            medicationId,
            quantity,
            reason
        ));

        closeReplenishmentForm();

        renderInventory();

        replenishmentForm.reset();

        alert("Остаток успешно пополнен.");
    } catch (error) {
        alert(
            "Не удалось пополнить остаток: " + error.message
        );
    }
});

  const editInventoryMedicationForm = document.getElementById("editInventoryMedicationForm");

editInventoryMedicationForm.addEventListener("submit", async event => {
    event.preventDefault();

    try {
        const medicationId = document.getElementById("editInventoryMedicationId").value;
        const name = document.getElementById("editInventoryMedicationName").value.trim();
        const warningThreshold = Number(
            document.getElementById("editInventoryWarningThreshold").value
        );

        if (!name) {
            alert("Укажи название препарата.");
            return;
        }

        if (!Number.isFinite(warningThreshold) || warningThreshold < 0) {
            alert("Укажи корректный порог предупреждения.");
            return;
        }

        const medication = appData.inventory.find(
            item => item.id === medicationId
        );

        if (!medication) {
            alert("Препарат не найден.");
            return;
        }

        if (
            medication.trackingMode !== "precise" &&
            !Number.isInteger(warningThreshold)
        ) {
            alert("Для этого режима учёта порог должен быть целым числом.");
            return;
        }

        await commitChange(data => updateInventoryMedication(data, medicationId, {
            name,
            warningThreshold
        }));

        closeEditInventoryMedicationForm();
        renderInventory();
        editInventoryMedicationForm.reset();

        alert("Данные препарата успешно обновлены.");
    } catch (error) {
        alert("Не удалось обновить препарат: " + error.message);
    }
});

  const adjustmentForm = document.getElementById("adjustmentForm");

adjustmentForm.addEventListener("submit", async event => {
    event.preventDefault();

    try {
        const medicationId = document.getElementById("adjustmentMedicationId").value;
        const quantity = Number(document.getElementById("adjustmentQuantity").value);
        const direction = document.getElementById("adjustmentDirection").value;
        const reason = document.getElementById("adjustmentReason").value.trim();

        if (!Number.isFinite(quantity) || quantity <= 0) {
            alert("Укажи корректное количество корректировки.");
            return;
        }

        if (!reason) {
            alert("Укажи причину корректировки.");
            return;
        }

        await commitChange(data => adjustInventoryMedication(
            data,
            medicationId,
            quantity,
            direction,
            reason
        ));
        closeAdjustmentForm();
        renderInventory();
        adjustmentForm.reset();

        alert("Остаток успешно скорректирован.");
    } catch (error) {
        alert("Не удалось скорректировать остаток: " + error.message);
    }
});

    // Правила складского учёта для форм выпуска
    const inventoryFormRules = {
        "Таблетки": {
            mode: "precise",
            units: ["таблетки"]
        },
        "Капсулы": {
            mode: "unit",
            units: ["капсулы"]
        },
        "Ампулы": {
            mode: "unit",
            units: ["ампулы"]
        },
        "Саше": {
            mode: "unit",
            units: ["саше"]
        },
        "Раствор": {
            mode: "precise",
            units: ["мл"]
        },
        "Капли": {
            mode: "precise",
            units: ["мл", "капли"]
        },
        "Сироп": {
            mode: "precise",
            units: ["мл"]
        },
        "Мазь": {
            mode: "usage",
            units: ["г", "тубы"]
        },
        "Крем": {
            mode: "usage",
            units: ["г", "тубы"]
        },
        "Гель": {
            mode: "usage",
            units: ["г", "тубы"]
        },
        "Спрей": {
            mode: "usage",
            units: ["флаконы"]
        }
    };

    const inventoryFormType = document.getElementById(
        "inventoryMedicationFormType"
    );

    const inventoryUnit = document.getElementById(
        "inventoryMedicationUnit"
    );

    const inventoryTrackingMode = document.getElementById(
        "inventoryTrackingMode"
    );

    const inventoryQuantity = document.getElementById(
        "inventoryMedicationQuantity"
    );

    const inventoryThreshold = document.getElementById(
        "inventoryWarningThreshold"
    );

    // Проверка целочисленного ввода
    function validateInventoryInteger(input) {
        const isPrecise =
            inventoryTrackingMode.value === "precise";

        if (
            !isPrecise &&
            input.value !== "" &&
            !Number.isInteger(Number(input.value))
        ) {
            input.setCustomValidity(
                "Для этой формы выпуска допускаются только целые числа."
            );
        } else {
            input.setCustomValidity("");
        }
    }

    // Обновление единицы и режима учёта
    function updateInventoryFormRules() {
        const rule = inventoryFormRules[inventoryFormType.value];

        inventoryUnit.replaceChildren();

        if (!rule) {
            inventoryUnit.add(
                new Option("Сначала выберите форму выпуска", "")
            );

            inventoryTrackingMode.value = "";
            return;
        }

        rule.units.forEach(unit => {
            inventoryUnit.add(new Option(unit, unit));
        });

        inventoryTrackingMode.value = rule.mode;

        const isPrecise = rule.mode === "precise";

        inventoryQuantity.step = isPrecise ? "any" : "1";
        inventoryThreshold.step = isPrecise ? "any" : "1";

        validateInventoryInteger(inventoryQuantity);
        validateInventoryInteger(inventoryThreshold);
    }

    // Обработчики регистрируются только один раз
    inventoryFormType.addEventListener(
        "change",
        updateInventoryFormRules
    );

    inventoryQuantity.addEventListener("input", () => {
        validateInventoryInteger(inventoryQuantity);
    });

    inventoryThreshold.addEventListener("input", () => {
        validateInventoryInteger(inventoryThreshold);
    });

  // Обработка создания расписания
const medicationScheduleForm = document.getElementById(
    "medicationScheduleForm"
);

  // Обработка создания расписания
medicationScheduleFormContent.addEventListener("submit", async event => {
    if (event.target.id !== "medicationScheduleForm") {
        return;
    }

    event.preventDefault();

    try {
        const medicationId = document.getElementById(
            "scheduleMedicationId"
        ).value;

        const medication = appData.inventory.find(
            item => item.id === medicationId
        );

        if (!medication || medication.archived) {
            throw new Error("Выбранный препарат недоступен.");
        }

        const dosage = document.getElementById(
            "scheduleDosage"
        ).value.trim();

        const quantityPerIntake = Number(
            document.getElementById("scheduleQuantity").value
        );

        const days = Array.from(
            document.querySelectorAll(
                'input[name="scheduleDay"]:checked'
            )
        ).map(input => Number(input.value));

        const times = Array.from(
            document.querySelectorAll(".schedule-time-input")
        ).map(input => ({
            time: input.value
        }));

      const startDate = document.getElementById(
    "scheduleStartDate"
).value;

const endDate = document.getElementById(
    "scheduleEndDate"
).value;

        if (!dosage) {
            throw new Error("Укажи дозировку.");
        }

        if (
            !Number.isFinite(quantityPerIntake) ||
            quantityPerIntake <= 0
        ) {
            throw new Error("Укажи корректное количество на один приём.");
        }

        if (
            medication.trackingMode !== "precise" &&
            !Number.isInteger(quantityPerIntake)
        ) {
            throw new Error(
                "Для выбранного режима учёта количество должно быть целым."
            );
        }

        if (days.length === 0) {
            throw new Error("Выбери хотя бы один день приёма.");
        }

        if (
            times.length === 0 ||
            times.some(item => !item.time)
        ) {
            throw new Error("Укажи время каждого приёма.");
        }

        const timeValues = times.map(item => item.time);

        if (new Set(timeValues).size !== timeValues.length) {
            throw new Error("Время приёма не должно повторяться.");
        }

const scheduleId = event.target.dataset.scheduleId;

if (scheduleId) {
    await commitChange(data => updateMedicationSchedule(data, {
        id: scheduleId,
        medicationId,
        dosage,
        quantityPerIntake,
        days,
        times,
        startDate,
        endDate: endDate || null
    }));

    closeMedicationScheduleForm();
    renderToday();
    renderSchedule();

    alert("Расписание успешно обновлено.");
} else {
    const schedule = createMedicationSchedule({
        medicationId,
        dosage,
        quantityPerIntake,
        days,
        times,
        startDate,
        endDate: endDate || null
    });

    await commitChange(data => addMedicationSchedule(data, schedule));

    closeMedicationScheduleForm();
    renderToday();
    renderSchedule();

    alert("Расписание успешно создано.");
}
    } catch (error) {
        alert("Не удалось создать расписание: " + error.message);
    }
});


function renderScheduleWeek() {
    const previousContainer =
        document.getElementById("scheduleWeekDaysPrevious");

    const currentContainer =
        document.getElementById("scheduleWeekDays");

    const nextContainer =
        document.getElementById("scheduleWeekDaysNext");

    const weekTitle =
        document.getElementById("scheduleWeekTitle");

    if (
        !previousContainer ||
        !currentContainer ||
        !nextContainer ||
        !weekTitle
    ) return;

    const dayNames = ["Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс"];

    function renderWeek(container, weekStart) {
        container.innerHTML = "";

        for (let i = 0; i < 7; i++) {
            const date = new Date(weekStart);
            date.setDate(date.getDate() + i);

            const dayElement = document.createElement("button");
            dayElement.type = "button";
            dayElement.className = "schedule-day";

            const dayName = document.createElement("span");
            dayName.className = "day-name";
            dayName.textContent = dayNames[i];

            const dayNumber = document.createElement("span");
            dayNumber.className = "day-number";
            dayNumber.textContent = date.getDate();

            dayElement.append(dayName, dayNumber);

            if (
                date.toDateString() ===
                selectedScheduleDate.toDateString()
            ) {
                dayElement.classList.add("active");
            }

            if (date.toDateString() === new Date().toDateString()) {
                dayElement.classList.add("today");
            }

            dayElement.addEventListener("click", () => {
                selectedScheduleDate = normalizeScheduleDate(date);
                renderScheduleWeek();
                renderSchedule();
            });

            container.appendChild(dayElement);
        }
    }

    const previousWeek = new Date(scheduleWeekStart);
    previousWeek.setDate(previousWeek.getDate() - 7);

    const nextWeek = new Date(scheduleWeekStart);
    nextWeek.setDate(nextWeek.getDate() + 7);

    renderWeek(previousContainer, previousWeek);
    renderWeek(currentContainer, scheduleWeekStart);
    renderWeek(nextContainer, nextWeek);

    const weekEnd = new Date(scheduleWeekStart);
    weekEnd.setDate(weekEnd.getDate() + 6);

    const monthNames = [
        "янв", "фев", "мар", "апр",
        "май", "июн", "июл", "авг",
        "сен", "окт", "ноя", "дек"
    ];

    const startMonth = monthNames[scheduleWeekStart.getMonth()];
    const endMonth = monthNames[weekEnd.getMonth()];

    weekTitle.textContent =
        startMonth === endMonth
            ? `${scheduleWeekStart.getDate()} – ${weekEnd.getDate()} ${endMonth}`
            : `${scheduleWeekStart.getDate()} ${startMonth} – ${weekEnd.getDate()} ${endMonth}`;
}


// Интерактивное перелистывание недель
const scheduleWeekDaysContainer =
    document.getElementById("scheduleWeekDays");


const scheduleWeekViewport =
    document.querySelector(".schedule-week-viewport");

const scheduleWeekTrack =
    document.getElementById("scheduleWeekTrack");

let scheduleTouchStartX = 0;
let scheduleTouchStartY = 0;
let scheduleTouchCurrentX = 0;

let scheduleIsDragging = false;
let scheduleIsHorizontalSwipe = false;
let scheduleIsAnimating = false;

const scheduleSwipeThreshold = 70;

scheduleWeekViewport.addEventListener("touchstart", event => {
    if (scheduleIsAnimating) return;

    const touch = event.touches[0];

    scheduleTouchStartX = touch.clientX;
    scheduleTouchStartY = touch.clientY;
    scheduleTouchCurrentX = touch.clientX;

    scheduleIsDragging = true;
    scheduleIsHorizontalSwipe = false;

    scheduleWeekTrack.classList.remove("is-dragging");

    scheduleWeekTrack.style.transform =
        "translateX(-33.333333%)";
}, { passive: true });

scheduleWeekViewport.addEventListener("touchmove", event => {
    if (!scheduleIsDragging || scheduleIsAnimating) return;

    const touch = event.touches[0];

    const deltaX = touch.clientX - scheduleTouchStartX;
    const deltaY = touch.clientY - scheduleTouchStartY;

    if (!scheduleIsHorizontalSwipe) {
        if (Math.abs(deltaX) < 8 && Math.abs(deltaY) < 8) {
            return;
        }

        if (Math.abs(deltaY) > Math.abs(deltaX)) {
            scheduleIsDragging = false;
            return;
        }

        scheduleIsHorizontalSwipe = true;

        scheduleWeekTrack.classList.add("is-dragging");
    }

    event.preventDefault();

    scheduleTouchCurrentX = touch.clientX;

    scheduleWeekTrack.style.transform =
        `translateX(calc(-33.333333% + ${deltaX}px))`;
}, { passive: false });

scheduleWeekViewport.addEventListener("touchend", event => {
    if (!scheduleIsDragging) return;

    if (event.changedTouches.length > 0) {
        scheduleTouchCurrentX = event.changedTouches[0].clientX;
    }

    scheduleIsDragging = false;

    if (!scheduleIsHorizontalSwipe) return;

    scheduleIsHorizontalSwipe = false;

    const deltaX = scheduleTouchCurrentX - scheduleTouchStartX;

    scheduleWeekTrack.classList.remove("is-dragging");

    if (Math.abs(deltaX) < scheduleSwipeThreshold) {
        scheduleWeekTrack.style.transform =
            "translateX(-33.333333%)";
        return;
    }

    const direction = deltaX < 0 ? 1 : -1;

    scheduleIsAnimating = true;

    scheduleWeekTrack.style.transform =
        direction > 0
            ? "translateX(-66.666667%)"
            : "translateX(0%)";

    const finishSwipe = event => {
        if (event.propertyName !== "transform") return;

        scheduleWeekTrack.removeEventListener(
            "transitionend",
            finishSwipe
        );

        scheduleWeekStart.setDate(
            scheduleWeekStart.getDate() + direction * 7
        );

        selectedScheduleDate.setDate(
            selectedScheduleDate.getDate() + direction * 7
        );

        renderScheduleWeek();
        renderSchedule();

        scheduleWeekTrack.style.transition = "none";

        scheduleWeekTrack.style.transform =
            "translateX(-33.333333%)";

        void scheduleWeekTrack.offsetWidth;

        scheduleWeekTrack.style.transition = "";

        scheduleIsAnimating = false;
    };

    scheduleWeekTrack.addEventListener(
        "transitionend",
        finishSwipe
    );
}, { passive: true });

scheduleWeekViewport.addEventListener("touchcancel", () => {
    if (!scheduleIsDragging) return;

    scheduleIsDragging = false;
    scheduleIsHorizontalSwipe = false;

    scheduleWeekTrack.classList.remove("is-dragging");

    scheduleWeekTrack.style.transform =
        "translateX(-33.333333%)";
}, { passive: true });

  
/* Переключение разделов склада свайпами */

const stockSectionsViewport =
    document.querySelector(".stock-sections-viewport");

const stockSectionsTrack =
    document.getElementById("stockSectionsTrack");

  const stockTabs = document.querySelectorAll(".stock-tab");

let stockActivePanel = 0;

let stockTouchStartX = 0;
let stockTouchStartY = 0;
let stockTouchCurrentX = 0;

let stockIsDragging = false;
let stockIsHorizontalSwipe = false;

const stockSwipeThreshold = 60;

  stockTabs.forEach(tab => {
    tab.addEventListener("click", () => {
        stockActivePanel = Number(tab.dataset.stockPanel);
        updateStockPanel();
    });
});

function updateStockPanel() {
    stockSectionsTrack.style.transform =
        `translateX(-${stockActivePanel * 33.333333}%)`;

      stockTabs.forEach((tab, index) => {
        tab.classList.toggle(
            "active",
            index === stockActivePanel
        );
    });

    const activePanel =
        stockSectionsTrack.children[stockActivePanel];

    const contentHeight = activePanel.scrollHeight;

    const viewportHeight = Math.max(
        contentHeight,
        window.innerHeight * 0.6
    );

    stockSectionsViewport.style.height =
        `${viewportHeight}px`;
}

stockSectionsTrack.addEventListener("touchstart", event => {
    const touch = event.touches[0];

    stockTouchStartX = touch.clientX;
    stockTouchStartY = touch.clientY;
    stockTouchCurrentX = touch.clientX;

    stockIsDragging = true;
    stockIsHorizontalSwipe = false;
}, { passive: true });

stockSectionsTrack.addEventListener("touchmove", event => {
    if (!stockIsDragging) return;

    const touch = event.touches[0];

    const deltaX = touch.clientX - stockTouchStartX;
    const deltaY = touch.clientY - stockTouchStartY;

    if (!stockIsHorizontalSwipe) {
        if (Math.abs(deltaX) < 8 && Math.abs(deltaY) < 8) {
            return;
        }

        if (Math.abs(deltaY) > Math.abs(deltaX)) {
            stockIsDragging = false;
            return;
        }

        stockIsHorizontalSwipe = true;
        stockSectionsTrack.classList.add("is-dragging");
    }

    event.preventDefault();

    stockTouchCurrentX = touch.clientX;

    const offset = stockActivePanel * 33.333333;

    stockSectionsTrack.style.transform =
        `translateX(calc(-${offset}% + ${deltaX}px))`;
}, { passive: false });

stockSectionsTrack.addEventListener("touchend", event => {
    if (!stockIsDragging) return;

    if (event.changedTouches.length > 0) {
        stockTouchCurrentX = event.changedTouches[0].clientX;
    }

    stockIsDragging = false;

    if (!stockIsHorizontalSwipe) return;

    stockIsHorizontalSwipe = false;

    const deltaX = stockTouchCurrentX - stockTouchStartX;

    stockSectionsTrack.classList.remove("is-dragging");

    if (Math.abs(deltaX) >= stockSwipeThreshold) {
        if (deltaX < 0 && stockActivePanel < 2) {
            stockActivePanel++;
        } else if (deltaX > 0 && stockActivePanel > 0) {
            stockActivePanel--;
        }
    }

    updateStockPanel();
}, { passive: true });

stockSectionsTrack.addEventListener("touchcancel", () => {
    if (!stockIsDragging) return;

    stockIsDragging = false;
    stockIsHorizontalSwipe = false;

    stockSectionsTrack.classList.remove("is-dragging");

    updateStockPanel();
}, { passive: true });



  // Отображение активных расписаний
function renderSchedule() {
    scheduleMedicationList.replaceChildren();

    // Обновляем недельный календарь
    renderScheduleWeek();

// Определяем день недели выбранной даты
const selectedWeekday = getWeekdayNumber(selectedScheduleDate);

// Дата в локальном формате YYYY-MM-DD
const selectedDateKey = [
    selectedScheduleDate.getFullYear(),
    String(selectedScheduleDate.getMonth() + 1).padStart(2, "0"),
    String(selectedScheduleDate.getDate()).padStart(2, "0")
].join("-");

// Отбираем расписания с учётом периода курса
const schedules = appData.schedules.filter(schedule => {
    if (
        !schedule.active ||
        !schedule.days.includes(selectedWeekday)
    ) {
        return false;
    }

    if (
        schedule.startDate &&
        selectedDateKey < schedule.startDate
    ) {
        return false;
    }

    if (
        schedule.endDate &&
        selectedDateKey > schedule.endDate
    ) {
        return false;
    }

    return true;
});

    const activeSchedules = schedules.filter(schedule => {
        const medication = appData.inventory.find(
            item => item.id === schedule.medicationId
        );

        return medication && !medication.archived;
    });

    if (activeSchedules.length === 0) {
        const emptyMessage = document.createElement("div");
        emptyMessage.className = "placeholder-card";
        emptyMessage.textContent = "На выбранный день приёмов нет.";

        scheduleMedicationList.append(emptyMessage);
        return;
    }

    activeSchedules.forEach(schedule => {
        const medication = appData.inventory.find(
            item => item.id === schedule.medicationId
        );

        const card = document.createElement("div");
        card.className = "schedule-medication-card";

        const info = document.createElement("div");
        info.className = "schedule-medication-info";

        const name = document.createElement("h3");
        name.className = "schedule-medication-name";
        name.textContent = medication.name;

        const dosage = document.createElement("div");
        dosage.className = "schedule-medication-dosage";
        dosage.textContent =
            `${schedule.dosage} · ${schedule.quantityPerIntake} ${medication.unit}`;

        const times = document.createElement("div");
        times.className = "schedule-medication-time";
        times.textContent = schedule.times
            .map(item => item.time)
            .sort()
            .join(" · ");

info.append(name, dosage, times);
card.append(info);

// Кнопка редактирования расписания
const editButton = document.createElement("button");
editButton.type = "button";
editButton.className = "schedule-edit-button";
editButton.textContent = "Редактировать";

editButton.addEventListener("click", () => {
    openMedicationScheduleForm(schedule.id);
});

card.append(editButton);

// Кнопка удаления расписания
const deleteButton = document.createElement("button");
deleteButton.type = "button";
deleteButton.className = "schedule-delete-button";
deleteButton.textContent = "Удалить";

deleteButton.addEventListener("click", async () => {
    const confirmed = confirm(
        `Удалить расписание препарата «${medication.name}»?`
    );

    if (!confirmed) {
        return;
    }

    try {
        await commitChange(data => deleteMedicationSchedule(data, schedule.id));

        renderToday();
        renderSchedule();

        alert("Расписание успешно удалено.");
    } catch (error) {
        alert(
            "Не удалось удалить расписание: " +
            error.message
        );
    }
});

card.append(deleteButton);

scheduleMedicationList.append(card);
    });
}

  // Переключение вкладок новой версии интерфейса
window.switchPage = function(pageId, navElement) {
    document.querySelectorAll(".page").forEach(page => {
        page.classList.remove("active");
    });

    const targetPage = document.getElementById(pageId);

    if (!targetPage) {
        return;
    }

    targetPage.classList.add("active");

    document.querySelectorAll(".nav-item").forEach(item => {
        item.classList.remove("active");
    });

    if (navElement) {
        navElement.classList.add("active");
    }

    if (pageId === "todayPage") {
        renderToday();
    }

    if (pageId === "schedulePage") {
        renderSchedule();
    }

    if (pageId === "historyPage") {
        if (!historyDate.value) {
            const latest = getPreferences().historyDate === "latest"
                ? Object.keys(appData.medicationHistory).sort().reverse()
                    .find(day => appData.medicationHistory[day].length)
                : null;
            historyDate.value = latest || localDateKey(new Date());
        }
        renderMedicationHistory();
    }

    if (pageId === "stockPage") {
    renderInventory();

    requestAnimationFrame(() => {
        updateStockPanel();
    });
}
};

    // Первоначальная отрисовка
    renderInventory();
    renderToday();
    renderSchedule();
    applyPreferences();
    const startPage = getPreferences().startPage;
    const startTab = document.querySelector(`.nav-item[onclick*="'${startPage}'"]`);
    window.switchPage(startPage, startTab);

    document.querySelector(".app").inert = false;
    document.getElementById("storageStatus").hidden = true;
})().catch(error => {
    document.getElementById("storageStatus").textContent =
        "Не удалось открыть хранилище: " + error.message;
});
