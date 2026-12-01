
(() => {
    "use strict";

    // Загружаем новую структуру данных приложения
    let appData = loadNewDataStructure();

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

archiveButton.addEventListener("click", () => {
    const confirmed = confirm(
        `Убрать препарат "${medication.name}" со склада? Если у него есть история или связанные расписания, он будет архивирован. Иначе будет удалён.`
    );

    if (!confirmed) {
        return;
    }

    try {
        const result = deleteInventoryMedication(
            appData,
            medication.id
        );

        saveNewDataStructure(appData);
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

    restoreButton.addEventListener("click", () => {
        const confirmed = confirm(
            `Восстановить препарат "${medication.name}"?`
        );

        if (!confirmed) {
            return;
        }

        try {
            restoreInventoryMedication(appData, medication.id);
            saveNewDataStructure(appData);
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

    const operations = [...appData.inventoryHistory].sort(
        (a, b) => new Date(b.createdAt) - new Date(a.createdAt)
    );

    if (operations.length === 0) {
        const emptyMessage = document.createElement("div");
        emptyMessage.className = "placeholder-card";
        emptyMessage.textContent = "История операций пока пуста.";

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
    const medications = getActiveInventoryMedications(appData);
    const archivedMedications = getArchivedInventoryMedications(appData);

    inventoryMedicationList.replaceChildren();
    archivedMedicationList.replaceChildren();

    if (medications.length === 0) {
        const emptyMessage = document.createElement("div");
        emptyMessage.className = "placeholder-card";
        emptyMessage.textContent = "Склад пока пуст. Добавьте первый препарат.";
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
        emptyMessage.textContent = "Архив пуст.";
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
        ).value = "0";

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

    inventoryMedicationForm.addEventListener("submit", event => {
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

            addInventoryMedicationWithInitialStock(
                appData,
                medication
            );

            saveNewDataStructure(appData);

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

replenishmentForm.addEventListener("submit", event => {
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

        replenishInventoryMedication(
            appData,
            medicationId,
            quantity,
            reason
        );

        saveNewDataStructure(appData);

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

editInventoryMedicationForm.addEventListener("submit", event => {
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

        updateInventoryMedication(appData, medicationId, {
            name,
            warningThreshold
        });

        saveNewDataStructure(appData);

        closeEditInventoryMedicationForm();
        renderInventory();
        editInventoryMedicationForm.reset();

        alert("Данные препарата успешно обновлены.");
    } catch (error) {
        alert("Не удалось обновить препарат: " + error.message);
    }
});

  const adjustmentForm = document.getElementById("adjustmentForm");

adjustmentForm.addEventListener("submit", event => {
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

        adjustInventoryMedication(
            appData,
            medicationId,
            quantity,
            direction,
            reason
        );

        saveNewDataStructure(appData);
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

    // Первоначальная отрисовка
    renderInventory();

    console.log("Medication Tracker UI загружен");
    console.log("Данные приложения:", appData);

})();
