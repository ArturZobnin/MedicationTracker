

        // Получаем текущую дату
        const currentDate = new Date();

        const dateOptions = {
            day: "numeric",
            month: "long",
            weekday: "long"
        };

        document.getElementById("currentDate").textContent =
            currentDate.toLocaleDateString("ru-RU", dateOptions);

// Стандартный список лекарств
const defaultMedications = [
    {
        id: 1,
        name: "Верошпирон",
        dosage: "50 мг",
        time: "08:00",
        days: [1, 2, 3, 4, 5, 6, 7]
    },
    {
        id: 2,
        name: "Афобазол",
        dosage: "1 таблетка",
        time: "08:30",
        days: [1, 2, 3, 4, 5, 6, 7]
    },
    {
        id: 3,
        name: "Аскорутин",
        dosage: "1 таблетка",
        time: "08:30",
        days: [1, 2, 3, 4, 5, 6, 7]
    },
    {
        id: 4,
        name: "Аевит",
        dosage: "1 капсула",
        time: "08:30",
        days: [1, 2, 3, 4, 5, 6, 7]
    },
    {
        id: 5,
        name: "Энтерол",
        dosage: "2 капсулы",
        time: "11:00",
        days: [1, 2, 3, 4, 5, 6, 7]
    }
];

// ================================
// Резервное копирование данных
// ================================

function createDataBackup() {

    const backup = {
        createdAt: new Date().toISOString(),

        medicationsList: localStorage.getItem(
            "medicationsList"
        ),

        medicationHistory: localStorage.getItem(
            "medicationHistory"
        )
    };

    localStorage.setItem(
        "medicationBackup",
        JSON.stringify(backup)
    );

}

// ================================
// Версия структуры данных
// ================================

const DATA_VERSION = 2;

function getDataVersion() {
    return Number(
        localStorage.getItem("medicationDataVersion") || 1
    );
}



// ================================
// Новая модель данных
// ================================

function createNewDataStructure() {

    return {
        version: DATA_VERSION,

        inventory: [],

        schedules: [],

        medicationHistory: {},

        inventoryHistory: []
    };

}

function validateNewDataStructure(data) {

    if (
        !data ||
        typeof data !== "object" ||
        Array.isArray(data) ||
        data.version !== DATA_VERSION
    ) {
        throw new Error("Некорректная версия или структура данных.");
    }

    if (
        !Array.isArray(data.inventory) ||
        !Array.isArray(data.schedules) ||
        !data.medicationHistory ||
        typeof data.medicationHistory !== "object" ||
        Array.isArray(data.medicationHistory) ||
        !Array.isArray(data.inventoryHistory)
    ) {
        throw new Error("Некорректная структура разделов данных.");
    }

    const isObject = value =>
        value !== null &&
        typeof value === "object" &&
        !Array.isArray(value);

    // Проверка склада

    const medicationIds = new Set();

    for (const medication of data.inventory) {

        if (
            !isObject(medication) ||
            typeof medication.id !== "string" ||
            !medication.id.trim() ||
            typeof medication.name !== "string" ||
            !medication.name.trim() ||
            typeof medication.form !== "string" ||
            !medication.form.trim() ||
            !["precise", "unit", "usage"].includes(
                medication.trackingMode
            ) ||
            typeof medication.quantity !== "number" ||
            !Number.isFinite(medication.quantity) ||
            medication.quantity < 0 ||
            typeof medication.unit !== "string" ||
            !medication.unit.trim() ||
            typeof medication.warningThreshold !== "number" ||
            !Number.isFinite(medication.warningThreshold) ||
            medication.warningThreshold < 0
        ) {
            throw new Error("Обнаружена некорректная запись склада.");
        }

        if (medicationIds.has(medication.id)) {
            throw new Error("Обнаружен повторяющийся ID лекарства.");
        }

        medicationIds.add(medication.id);

        if (
            medication.trackingMode !== "precise" &&
            (
                !Number.isInteger(medication.quantity) ||
                !Number.isInteger(medication.warningThreshold)
            )
        ) {
            throw new Error("Некорректное количество лекарства.");
        }
    }

    // Проверка расписаний

    const scheduleIds = new Set();

    for (const schedule of data.schedules) {

        if (
            !isObject(schedule) ||
            typeof schedule.id !== "string" ||
            !schedule.id.trim() ||
            typeof schedule.medicationId !== "string" ||
            !medicationIds.has(schedule.medicationId) ||
            typeof schedule.dosage !== "string" ||
            !schedule.dosage.trim() ||
            typeof schedule.quantityPerIntake !== "number" ||
            !Number.isFinite(schedule.quantityPerIntake) ||
            schedule.quantityPerIntake <= 0 ||
            !Array.isArray(schedule.times) ||
            schedule.times.length === 0 ||
            !Array.isArray(schedule.days) ||
            schedule.days.length === 0 ||
            typeof schedule.active !== "boolean"
        ) {
            throw new Error("Обнаружена некорректная запись расписания.");
        }

        if (scheduleIds.has(schedule.id)) {
            throw new Error("Обнаружен повторяющийся ID расписания.");
        }
              // Проверка дат курса лечения

        if (
            schedule.startDate !== undefined &&
            !isValidScheduleDate(schedule.startDate)
        ) {
            throw new Error(
                "Некорректная дата начала курса в расписании."
            );
        }

        if (
            schedule.endDate !== undefined &&
            schedule.endDate !== null &&
            (
                !isValidScheduleDate(schedule.endDate) ||
                (
                    schedule.startDate !== undefined &&
                    schedule.endDate < schedule.startDate
                )
            )
        ) {
            throw new Error(
                "Некорректная дата окончания курса в расписании."
            );
        }

        scheduleIds.add(schedule.id);

        const timeIds = new Set();
        const timeValues = new Set();

        for (const timeEntry of schedule.times) {

            if (
                !isObject(timeEntry) ||
                typeof timeEntry.id !== "string" ||
                !timeEntry.id.trim() ||
                typeof timeEntry.time !== "string" ||
                !/^([01]\d|2[0-3]):[0-5]\d$/.test(timeEntry.time) ||
                timeIds.has(timeEntry.id) ||
                timeValues.has(timeEntry.time)
            ) {
                throw new Error("Обнаружено некорректное время приёма.");
            }

            timeIds.add(timeEntry.id);
            timeValues.add(timeEntry.time);
        }

        if (
            schedule.days.some(
                day => !Number.isInteger(day) || day < 1 || day > 7
            ) ||
            new Set(schedule.days).size !== schedule.days.length
        ) {
            throw new Error("Обнаружены некорректные дни расписания.");
        }

       const medication = data.inventory.find(
    item => item.id === schedule.medicationId
);

if (
    medication.archived === true &&
    schedule.active === true
) {
    throw new Error(
        "Архивированное лекарство не может иметь активное расписание."
    );
}

if (
    medication.trackingMode !== "precise" &&
    !Number.isInteger(schedule.quantityPerIntake)
) {
    throw new Error("Некорректное количество лекарства в расписании.");
}
    }

    // Проверка истории приёмов

    const historyRecordIds = new Set();
    const historyEventIds = new Set();

    for (const [dateKey, records] of Object.entries(data.medicationHistory)) {

        const dateParts = dateKey.match(/^(\d{4})-(\d{2})-(\d{2})$/);

        if (!dateParts || !Array.isArray(records)) {
            throw new Error("Некорректный раздел истории приёмов.");
        }

        const year = Number(dateParts[1]);
        const month = Number(dateParts[2]);
        const day = Number(dateParts[3]);

        const parsedDate = new Date(year, month - 1, day);

        if (
            parsedDate.getFullYear() !== year ||
            parsedDate.getMonth() !== month - 1 ||
            parsedDate.getDate() !== day
        ) {
            throw new Error("Некорректная дата истории приёмов.");
        }

        for (const record of records) {

            if (
                !isObject(record) ||
                typeof record.id !== "string" ||
                !record.id.trim() ||
                typeof record.eventId !== "string" ||
                !record.eventId.trim() ||
                typeof record.scheduleId !== "string" ||
                !record.scheduleId.trim() ||
                typeof record.timeId !== "string" ||
                !record.timeId.trim() ||
                typeof record.medicationId !== "string" ||
                !record.medicationId.trim() ||
                record.scheduledDate !== dateKey ||
                typeof record.scheduledTime !== "string" ||
                !/^([01]\d|2[0-3]):[0-5]\d$/.test(record.scheduledTime) ||
                typeof record.takenAt !== "string" ||
                Number.isNaN(Date.parse(record.takenAt)) ||
                !["taken", "undone"].includes(record.status) ||
                !isObject(record.medicationSnapshot)
            ) {
                throw new Error("Обнаружена некорректная запись истории.");
            }

            if (
                historyRecordIds.has(record.id) ||
                historyEventIds.has(record.eventId)
            ) {
                throw new Error("Обнаружен повторяющийся ID записи истории.");
            }

            historyRecordIds.add(record.id);
            historyEventIds.add(record.eventId);

            const snapshot = record.medicationSnapshot;

            if (
                typeof snapshot.name !== "string" ||
                !snapshot.name.trim() ||
                typeof snapshot.form !== "string" ||
                !snapshot.form.trim() ||
                typeof snapshot.dosage !== "string" ||
                !snapshot.dosage.trim() ||
                typeof snapshot.quantity !== "number" ||
                !Number.isFinite(snapshot.quantity) ||
                snapshot.quantity <= 0 ||
                typeof snapshot.unit !== "string" ||
                !snapshot.unit.trim() ||
                !["precise", "unit", "usage"].includes(snapshot.trackingMode)
            ) {
                throw new Error("Некорректный снимок лекарства в истории.");
            }

            if (
                snapshot.trackingMode !== "precise" &&
                !Number.isInteger(snapshot.quantity)
            ) {
                throw new Error("Некорректное количество в снимке лекарства.");
            }

            if (record.status === "undone") {

                if (
                    typeof record.undoneAt !== "string" ||
                    Number.isNaN(Date.parse(record.undoneAt)) ||
                    typeof record.undoOperationId !== "string" ||
                    !record.undoOperationId.trim()
                ) {
                    throw new Error("Некорректные данные отмены приёма.");
                }
            }
        }
    }

        // Проверка журнала складских операций

    const operationIds = new Set();
    const operationsById = new Map();

    const recordsById = new Map();
    const recordsByEventId = new Map();

    const allowedOperationTypes = [
        "initial",
        "replenishment",
        "manual_adjustment",
        "usage",
        "intake",
        "intake_undo"
    ];

    // Индексируем записи истории

    for (const records of Object.values(data.medicationHistory)) {

        for (const record of records) {
            recordsById.set(record.id, record);
            recordsByEventId.set(record.eventId, record);
        }
    }

    // Проверяем структуру и уникальность операций

    for (const operation of data.inventoryHistory) {

        if (
            !isObject(operation) ||
            typeof operation.id !== "string" ||
            !operation.id.trim() ||
            typeof operation.medicationId !== "string" ||
            !medicationIds.has(operation.medicationId) ||
            !allowedOperationTypes.includes(operation.type) ||
            typeof operation.quantity !== "number" ||
            !Number.isFinite(operation.quantity) ||
            operation.quantity <= 0
        ) {
            throw new Error(
                "Обнаружена некорректная складская операция."
            );
        }

        if (operationIds.has(operation.id)) {
            throw new Error(
                "Обнаружен повторяющийся ID складской операции."
            );
        }

        operationIds.add(operation.id);
        operationsById.set(operation.id, operation);

        const medication = data.inventory.find(
            item => item.id === operation.medicationId
        );

        if (
            medication.trackingMode !== "precise" &&
            !Number.isInteger(operation.quantity)
        ) {
            throw new Error(
                "Некорректное количество в складской операции."
            );
        }

        if (operation.type === "manual_adjustment") {

            if (
                !["increase", "decrease"].includes(
                    operation.direction
                )
            ) {
                throw new Error(
                    "Некорректное направление ручной корректировки."
                );
            }

        } else if (operation.direction !== null) {

            throw new Error(
                "Неожиданное направление складской операции."
            );
        }

        if (operation.type === "intake") {

            if (
                typeof operation.intakeEventId !== "string" ||
                !operation.intakeEventId.trim() ||
                typeof operation.intakeRecordId !== "string" ||
                !operation.intakeRecordId.trim()
            ) {
                throw new Error(
                    "У операции приёма отсутствует связь с историей."
                );
            }

                } else if (
            operation.intakeEventId !== null ||
            operation.intakeRecordId !== null
        ) {

            throw new Error(
                "У складской операции обнаружена лишняя связь с приёмом."
            );
        }

        if (operation.type === "intake_undo") {

            if (
                typeof operation.relatedOperationId !== "string" ||
                !operation.relatedOperationId.trim()
            ) {
                throw new Error(
                    "У операции отмены отсутствует исходная операция."
                );
            }

        } else if (operation.relatedOperationId !== null) {

            throw new Error(
                "У складской операции обнаружена лишняя связь с отменой."
            );
        }
    }

    // Проверяем связи операций приёма с историей

    for (const operation of data.inventoryHistory) {

        if (operation.type === "intake") {

            const record = recordsById.get(
                operation.intakeRecordId
            );

            if (
                !record ||
                record.eventId !== operation.intakeEventId ||
                record.medicationId !== operation.medicationId
            ) {
                throw new Error(
                    "Операция приёма не связана с соответствующей записью истории."
                );
            }
        }

        if (operation.type === "intake_undo") {

            const originalOperation = operationsById.get(
                operation.relatedOperationId
            );

            if (
                !originalOperation ||
                originalOperation.type !== "intake" ||
                originalOperation.medicationId !== operation.medicationId ||
                originalOperation.quantity !== operation.quantity
            ) {
                throw new Error(
                    "Операция отмены не связана с исходным приёмом."
                );
            }

            const record = recordsById.get(
                originalOperation.intakeRecordId
            );

            if (
                !record ||
                record.status !== "undone" ||
                record.undoOperationId !== operation.id
            ) {
                throw new Error(
                    "Операция отмены не согласована с историей приёмов."
                );
            }
        }
    }

    // Проверяем обратные связи истории с журналом операций

    for (const record of recordsById.values()) {

        const intakeOperation = data.inventoryHistory.find(
            operation =>
                operation.type === "intake" &&
                operation.intakeRecordId === record.id
        );

        if (!intakeOperation) {
            throw new Error(
                "Запись истории не имеет соответствующей операции приёма."
            );
        }

        if (
            intakeOperation.intakeEventId !== record.eventId ||
            intakeOperation.medicationId !== record.medicationId
        ) {
            throw new Error(
                "Запись истории не согласована с операцией приёма."
            );
        }

        const undoOperations = data.inventoryHistory.filter(
            operation =>
                operation.type === "intake_undo" &&
                operation.relatedOperationId === intakeOperation.id
        );

        if (record.status === "taken" && undoOperations.length !== 0) {
            throw new Error(
                "Для активного приёма обнаружена операция отмены."
            );
        }

        if (record.status === "undone") {

            if (
                undoOperations.length !== 1 ||
                record.undoOperationId !== undoOperations[0].id
            ) {
                throw new Error(
                    "Отменённая запись не имеет корректной операции восстановления."
                );
            }
        }
    }
    return true;
}

// ================================
// Хранилище новой версии данных
// ================================

const NEW_DATA_STORAGE_KEY = "medicationAppDataV2";

function loadNewDataStructure() {

    const savedData = localStorage.getItem(
        NEW_DATA_STORAGE_KEY
    );

    if (!savedData) {
        return createNewDataStructure();
    }

    let data;

    try {
        data = JSON.parse(savedData);
    } catch {
        throw new Error(
            "Не удалось прочитать данные новой версии."
        );
    }

    try {
        validateNewDataStructure(data);
    } catch (error) {
        throw new Error(
            `Структура данных новой версии повреждена: ${error.message}`
        );
    }

    return data;
}

function saveNewDataStructure(data) {

    // Проверяем всю структуру, включая вложенные записи
    validateNewDataStructure(data);

    // Сохраняем только после успешной проверки
    localStorage.setItem(
        NEW_DATA_STORAGE_KEY,
        JSON.stringify(data)
    );

}

// ================================
// Генерация идентификаторов
// ================================

function generateId(prefix = "id") {

    if (
        typeof crypto !== "undefined" &&
        typeof crypto.randomUUID === "function"
    ) {
        return `${prefix}_${crypto.randomUUID()}`;
    }

    return `${prefix}_${Date.now()}_${Math.random()
        .toString(36)
        .slice(2, 10)}`;

}


// ================================
// Создание складского лекарства
// ================================

function createInventoryMedication(options) {
    if (
        !options ||
        typeof options !== "object" ||
        Array.isArray(options)
    ) {
        throw new Error("Некорректные данные лекарства.");
    }

    const {
        name,
        form,
        trackingMode,
        quantity,
        unit,
        warningThreshold = 0
    } = options;

    if (
        typeof name !== "string" ||
        !name.trim()
    ) {
        throw new Error("Укажите название лекарства.");
    }

    if (
        typeof form !== "string" ||
        !form.trim()
    ) {
        throw new Error("Укажите форму лекарства.");
    }

    const allowedModes = [
        "precise",
        "unit",
        "usage"
    ];

    if (!allowedModes.includes(trackingMode)) {
        throw new Error("Неизвестный режим складского учёта.");
    }

    if (
        !Number.isFinite(quantity) ||
        quantity < 0
    ) {
        throw new Error("Некорректное количество лекарства.");
    }

    if (
        trackingMode !== "precise" &&
        !Number.isInteger(quantity)
    ) {
        throw new Error(
            "Количество упаковок и отдельных единиц должно быть целым."
        );
    }

    if (
        !Number.isFinite(warningThreshold) ||
        warningThreshold < 0
    ) {
        throw new Error("Некорректный порог предупреждения.");
    }

    if (
        trackingMode !== "precise" &&
        !Number.isInteger(warningThreshold)
    ) {
        throw new Error(
            "Порог предупреждения должен быть целым числом."
        );
    }

    if (
        typeof unit !== "string" ||
        !unit.trim()
    ) {
        throw new Error("Укажите единицу учёта.");
    }

    const now = new Date().toISOString();

    return {
        id: generateId("medication"),
        name: name.trim(),
        form: form.trim(),
        trackingMode,
        quantity: 0,
        unit: unit.trim(),
        warningThreshold,
        createdAt: now,
        updatedAt: now
    };
}

// Проверка даты в формате YYYY-MM-DD
function isValidScheduleDate(value) {
    if (
        typeof value !== "string" ||
        !/^\d{4}-\d{2}-\d{2}$/.test(value)
    ) {
        return false;
    }

    const [year, month, day] = value.split("-").map(Number);
    const date = new Date(year, month - 1, day);

    return (
        date.getFullYear() === year &&
        date.getMonth() === month - 1 &&
        date.getDate() === day
    );
}


// ================================
// Создание назначения расписания
// ================================

function createMedicationSchedule(options) {
    if (
        !options ||
        typeof options !== "object" ||
        Array.isArray(options)
    ) {
        throw new Error("Некорректные данные расписания.");
    }

    const {
    medicationId,
    dosage,
    quantityPerIntake,
    times,
    days,
    startDate,
    endDate = null
} = options;

  if (!isValidScheduleDate(startDate)) {
    throw new Error("Укажите корректную дату начала курса.");
}

if (
    endDate !== null &&
    (
        !isValidScheduleDate(endDate) ||
        endDate < startDate
    )
) {
    throw new Error("Дата окончания курса не может быть раньше даты начала.");
}

    if (
        typeof medicationId !== "string" ||
        !medicationId.trim()
    ) {
        throw new Error("Не указано складское лекарство.");
    }

    if (
        typeof dosage !== "string" ||
        !dosage.trim()
    ) {
        throw new Error("Укажите дозировку.");
    }

    if (
        !Number.isFinite(quantityPerIntake) ||
        quantityPerIntake <= 0
    ) {
        throw new Error("Некорректное количество на приём.");
    }

    if (!Array.isArray(times) || times.length === 0) {
        throw new Error("Добавьте хотя бы одно время приёма.");
    }

    if (!Array.isArray(days) || days.length === 0) {
        throw new Error("Выберите хотя бы один день недели.");
    }

    const normalizedTimes = times.map(item => {
        if (
            !item ||
            typeof item.time !== "string" ||
            !/^([01]\d|2[0-3]):[0-5]\d$/.test(item.time)
        ) {
            throw new Error("Некорректное время приёма.");
        }

        return {
            id: generateId("time"),
            time: item.time
        };
    });

    const uniqueTimes = new Set(
        normalizedTimes.map(item => item.time)
    );

    if (uniqueTimes.size !== normalizedTimes.length) {
        throw new Error("Время приёма не должно повторяться.");
    }

    const normalizedDays = [...new Set(days)];

    if (
        normalizedDays.some(
            day => !Number.isInteger(day) || day < 1 || day > 7
        )
    ) {
        throw new Error("Некорректные дни недели.");
    }

    const now = new Date().toISOString();

    return {
    id: generateId("schedule"),
    medicationId: medicationId.trim(),
    dosage: dosage.trim(),
    quantityPerIntake,
    times: normalizedTimes,
    days: normalizedDays.sort((a, b) => a - b),
    startDate,
    endDate,
    createdAt: now,
    updatedAt: now,
    active: true
};
}


// ================================
// Добавление лекарства в склад
// ================================

function addInventoryMedication(data, medication) {

    if (!data || !Array.isArray(data.inventory)) {
        throw new Error("Некорректная структура склада.");
    }

    if (!medication || !medication.id) {
        throw new Error("Некорректная запись лекарства.");
    }

    const alreadyExists = data.inventory.some(
        item => item.id === medication.id
    );

    if (alreadyExists) {
        throw new Error(
            "Лекарство с таким идентификатором уже существует."
        );
    }

    data.inventory.push(medication);

    return medication;

}


// ================================
// Добавление лекарства с начальным остатком
// ================================

function addInventoryMedicationWithInitialStock(
    data,
    options
) {
    if (
        !data ||
        !Array.isArray(data.inventory) ||
        !Array.isArray(data.inventoryHistory)
    ) {
        throw new Error(
            "Некорректная структура складских данных."
        );
    }

    if (
        !options ||
        typeof options !== "object" ||
        Array.isArray(options)
    ) {
        throw new Error(
            "Некорректные данные лекарства."
        );
    }

    const initialQuantity = options.quantity;

    if (
        !Number.isFinite(initialQuantity) ||
        initialQuantity < 0
    ) {
        throw new Error(
            "Некорректный начальный остаток."
        );
    }

    if (
        options.trackingMode !== "precise" &&
        !Number.isInteger(initialQuantity)
    ) {
        throw new Error(
            "Начальный остаток должен быть целым числом."
        );
    }

    const medication = createInventoryMedication({
        ...options,
        quantity: 0
    });

    addInventoryMedication(data, medication);

    if (initialQuantity > 0) {
        const operation = createInventoryOperation({
            medicationId: medication.id,
            type: "initial",
            quantity: initialQuantity,
            reason: "Начальный остаток"
        });

        try {
            applyInventoryOperation(data, operation);
        } catch (error) {
            data.inventory = data.inventory.filter(
                item => item.id !== medication.id
            );

            throw error;
        }
    }

    return medication;
}

// ================================
// Добавление назначения в расписание
// ================================

function addMedicationSchedule(data, schedule) {
    if (
        !data ||
        !Array.isArray(data.inventory) ||
        !Array.isArray(data.schedules)
    ) {
        throw new Error(
            "Некорректная структура данных расписания."
        );
    }

    if (
        !schedule ||
        typeof schedule !== "object" ||
        Array.isArray(schedule)
    ) {
        throw new Error("Некорректное расписание.");
    }

    if (
        typeof schedule.id !== "string" ||
        !schedule.id.trim()
    ) {
        throw new Error("Не указан ID расписания.");
    }

    if (
        data.schedules.some(item => item.id === schedule.id)
    ) {
        throw new Error(
            "Расписание с таким ID уже существует."
        );
    }

    if (
        typeof schedule.medicationId !== "string" ||
        !schedule.medicationId.trim()
    ) {
        throw new Error("Не указано складское лекарство.");
    }

    if (
        typeof schedule.dosage !== "string" ||
        !schedule.dosage.trim()
    ) {
        throw new Error("Не указана дозировка.");
    }

    if (typeof schedule.active !== "boolean") {
        throw new Error("Некорректный статус расписания.");
    }

    if (
        !Array.isArray(schedule.times) ||
        schedule.times.length === 0
    ) {
        throw new Error("Добавьте время приёма.");
    }

    if (
        !Array.isArray(schedule.days) ||
        schedule.days.length === 0
    ) {
        throw new Error("Выберите дни недели.");
    }

    const timeIds = new Set();
    const timeValues = new Set();

    for (const item of schedule.times) {
        if (
            !item ||
            typeof item !== "object" ||
            typeof item.id !== "string" ||
            !item.id.trim() ||
            typeof item.time !== "string" ||
            !/^([01]\d|2[0-3]):[0-5]\d$/.test(item.time)
        ) {
            throw new Error("Обнаружено некорректное время приёма.");
        }

        if (timeIds.has(item.id)) {
            throw new Error("ID времени приёма повторяется.");
        }

        if (timeValues.has(item.time)) {
            throw new Error("Время приёма не должно повторяться.");
        }

        timeIds.add(item.id);
        timeValues.add(item.time);
    }

    const uniqueDays = new Set(schedule.days);

    if (
        uniqueDays.size !== schedule.days.length ||
        schedule.days.some(
            day => !Number.isInteger(day) || day < 1 || day > 7
        )
    ) {
        throw new Error("Некорректные дни недели.");
    }

    const medications = data.inventory.filter(
        item => item && item.id === schedule.medicationId
    );

    if (medications.length === 0) {
        throw new Error(
            "Связанное лекарство отсутствует на складе."
        );
    }

    if (medications.length > 1) {
        throw new Error(
            "Обнаружены дубликаты лекарства на складе."
        );
    }

    const medication = medications[0];

  if (medication.archived === true) {
    throw new Error(
        "Нельзя добавить архивированное лекарство в расписание. Сначала восстановите его из архива."
    );
  }

    if (
        !["precise", "unit", "usage"].includes(
            medication.trackingMode
        )
    ) {
        throw new Error(
            "Некорректный режим складского учёта."
        );
    }

    if (
        !Number.isFinite(schedule.quantityPerIntake) ||
        schedule.quantityPerIntake <= 0
    ) {
        throw new Error(
            "Некорректное количество на приём."
        );
    }

    if (
        medication.trackingMode !== "precise" &&
        !Number.isInteger(schedule.quantityPerIntake)
    ) {
        throw new Error(
            "Для этого режима количество на приём должно быть целым."
        );
    }

    data.schedules.push(schedule);

    return schedule;
}

// ================================
// Редактирование назначения расписания
// ================================

function updateMedicationSchedule(data, updatedSchedule) {
    if (
        !data ||
        !Array.isArray(data.inventory) ||
        !Array.isArray(data.schedules)
    ) {
        throw new Error("Некорректная структура данных расписания.");
    }

    if (
        !updatedSchedule ||
        typeof updatedSchedule !== "object" ||
        Array.isArray(updatedSchedule) ||
        typeof updatedSchedule.id !== "string"
    ) {
        throw new Error("Некорректные данные обновления расписания.");
    }

    const matches = data.schedules.filter(
        item => item.id === updatedSchedule.id
    );

    if (matches.length !== 1) {
        throw new Error("Не удалось однозначно определить расписание.");
    }

    const currentSchedule = matches[0];

    const medication = data.inventory.find(
        item => item.id === updatedSchedule.medicationId
    );

    if (!medication || medication.archived === true) {
        throw new Error("Выбранный препарат недоступен.");
    }

    if (
        typeof updatedSchedule.dosage !== "string" ||
        !updatedSchedule.dosage.trim()
    ) {
        throw new Error("Укажите дозировку.");
    }

    if (
        !Number.isFinite(updatedSchedule.quantityPerIntake) ||
        updatedSchedule.quantityPerIntake <= 0
    ) {
        throw new Error("Некорректное количество на приём.");
    }

    if (
        medication.trackingMode !== "precise" &&
        !Number.isInteger(updatedSchedule.quantityPerIntake)
    ) {
        throw new Error("Количество на приём должно быть целым.");
    }

    if (!isValidScheduleDate(updatedSchedule.startDate)) {
        throw new Error("Укажите корректную дату начала курса.");
    }

    if (
        updatedSchedule.endDate !== null &&
        (
            !isValidScheduleDate(updatedSchedule.endDate) ||
            updatedSchedule.endDate < updatedSchedule.startDate
        )
    ) {
        throw new Error("Некорректная дата окончания курса.");
    }

    if (
        !Array.isArray(updatedSchedule.days) ||
        updatedSchedule.days.length === 0 ||
        updatedSchedule.days.some(
            day => !Number.isInteger(day) || day < 1 || day > 7
        ) ||
        new Set(updatedSchedule.days).size !== updatedSchedule.days.length
    ) {
        throw new Error("Выберите корректные дни приёма.");
    }

    if (
        !Array.isArray(updatedSchedule.times) ||
        updatedSchedule.times.length === 0
    ) {
        throw new Error("Добавьте хотя бы одно время приёма.");
    }

    const usedTimes = new Set();

    const normalizedTimes = updatedSchedule.times.map(item => {
        if (
            !item ||
            typeof item.time !== "string" ||
            !/^([01]\d|2[0-3]):[0-5]\d$/.test(item.time)
        ) {
            throw new Error("Некорректное время приёма.");
        }

        if (usedTimes.has(item.time)) {
            throw new Error("Время приёма не должно повторяться.");
        }

        usedTimes.add(item.time);

const sameIntakeConfiguration =
    currentSchedule.medicationId === updatedSchedule.medicationId &&
    currentSchedule.dosage === updatedSchedule.dosage &&
    currentSchedule.quantityPerIntake ===
        updatedSchedule.quantityPerIntake;

const existingTime = sameIntakeConfiguration
    ? currentSchedule.times.find(
        oldTime => oldTime.time === item.time
    )
    : null;

        return {
            id: existingTime
                ? existingTime.id
                : generateId("time"),
            time: item.time
        };
    });

    const now = new Date().toISOString();

    Object.assign(currentSchedule, {
        medicationId: updatedSchedule.medicationId,
        dosage: updatedSchedule.dosage.trim(),
        quantityPerIntake: updatedSchedule.quantityPerIntake,
        days: [...updatedSchedule.days].sort((a, b) => a - b),
        times: normalizedTimes,
        startDate: updatedSchedule.startDate,
        endDate: updatedSchedule.endDate,
        updatedAt: now
    });

    return currentSchedule;
}

// ================================
// Изменение статуса расписания
// ================================

function setMedicationScheduleActive(
    data,
    scheduleId,
    active
) {
    if (
        !data ||
        !Array.isArray(data.inventory) ||
        !Array.isArray(data.schedules)
    ) {
        throw new Error(
            "Некорректная структура данных расписания."
        );
    }

    if (
        typeof scheduleId !== "string" ||
        !scheduleId.trim()
    ) {
        throw new Error("Не указан ID расписания.");
    }

    if (typeof active !== "boolean") {
        throw new Error("Некорректный статус расписания.");
    }

    const schedules = data.schedules.filter(
        schedule =>
            schedule &&
            schedule.id === scheduleId
    );

    if (schedules.length === 0) {
        throw new Error("Расписание не найдено.");
    }

    if (schedules.length > 1) {
        throw new Error(
            "Обнаружены дубликаты расписания."
        );
    }

    const schedule = schedules[0];

    const medications = data.inventory.filter(
        medication =>
            medication &&
            medication.id === schedule.medicationId
    );

    if (medications.length !== 1) {
        throw new Error(
            "Не удалось однозначно определить лекарство на складе."
        );
    }

    const medication = medications[0];

    if (
        active === true &&
        medication.archived === true
    ) {
        throw new Error(
            "Нельзя активировать расписание архивированного лекарства. Сначала восстановите лекарство из архива."
        );
    }

    schedule.active = active;
    schedule.updatedAt = new Date().toISOString();

    return schedule;
}

// ================================
// Получение номера дня недели
// ================================

function getWeekdayNumber(date) {
    if (
        !(date instanceof Date) ||
        Number.isNaN(date.getTime())
    ) {
        throw new Error("Некорректная дата.");
    }

    const day = date.getDay();

    return day === 0 ? 7 : day;
}

// ================================
// Получение событий приёма на дату
// ================================

function getScheduledIntakeEvents(data, date) {
    if (
        !data ||
        !Array.isArray(data.inventory) ||
        !Array.isArray(data.schedules)
    ) {
        throw new Error(
            "Некорректная структура данных расписания."
        );
    }

    if (
        !(date instanceof Date) ||
        Number.isNaN(date.getTime())
    ) {
        throw new Error("Некорректная дата.");
    }

    const weekday = getWeekdayNumber(date);

    const year = date.getFullYear();
    const month = String(date.getMonth() + 1).padStart(2, "0");
    const day = String(date.getDate()).padStart(2, "0");

    const dateKey = `${year}-${month}-${day}`;

    const events = [];

    for (const schedule of data.schedules) {
    if (
        !schedule ||
        typeof schedule !== "object" ||
        schedule.active !== true
    ) {
        continue;
    }

          // Проверка периода курса лечения

    if (
        schedule.startDate &&
        dateKey < schedule.startDate
    ) {
        continue;
    }

    if (
        schedule.endDate &&
        dateKey > schedule.endDate
    ) {
        continue;
    }

    if (
        !Array.isArray(schedule.days) ||
        !schedule.days.includes(weekday)
    ) {
        continue;
    }

    if (
        !Array.isArray(schedule.times) ||
        schedule.times.length === 0
    ) {
        continue;
    }

        const medications = data.inventory.filter(
    item =>
        item &&
        item.id === schedule.medicationId
);

if (medications.length !== 1) {
    continue;
}

const medication = medications[0];

if (medication.archived === true) {
    continue;
}

      const usedTimeIds = new Set();

     for (const timeEntry of schedule.times) {
    if (
        !timeEntry ||
        typeof timeEntry !== "object" ||
        typeof timeEntry.id !== "string" ||
        !timeEntry.id.trim() ||
        typeof timeEntry.time !== "string" ||
        !/^([01]\d|2[0-3]):[0-5]\d$/.test(timeEntry.time)
    ) {
        continue;
    }

       if (usedTimeIds.has(timeEntry.id)) {
    continue;
}

usedTimeIds.add(timeEntry.id);

    events.push({
                id: `${schedule.id}:${timeEntry.id}:${dateKey}`,
                scheduleId: schedule.id,
                timeId: timeEntry.id,
                medicationId: medication.id,
                date: dateKey,
                time: timeEntry.time,
                medicationName: medication.name,
                medicationForm: medication.form,
                dosage: schedule.dosage,
                quantityPerIntake: schedule.quantityPerIntake,
                unit: medication.unit,
                trackingMode: medication.trackingMode
            });
        }
    }

    events.sort((a, b) => a.time.localeCompare(b.time));

    return events;
}

// ================================
// Создание записи истории приёма
// ================================

function createMedicationIntakeRecord(event) {
    if (
        !event ||
        typeof event !== "object" ||
        Array.isArray(event)
    ) {
        throw new Error("Некорректное событие приёма.");
    }

    const requiredStrings = [
        "id",
        "scheduleId",
        "timeId",
        "medicationId",
        "date",
        "time",
        "medicationName",
        "medicationForm",
        "dosage",
        "unit",
        "trackingMode"
    ];

    for (const field of requiredStrings) {
        if (
            typeof event[field] !== "string" ||
            !event[field].trim()
        ) {
            throw new Error(
                `Некорректное поле события: ${field}.`
            );
        }
    }

    if (
        !Number.isFinite(event.quantityPerIntake) ||
        event.quantityPerIntake <= 0
    ) {
        throw new Error(
            "Некорректное количество лекарства на приём."
        );
    }

    if (
        !/^([01]\d|2[0-3]):[0-5]\d$/.test(event.time)
    ) {
        throw new Error("Некорректное время по расписанию.");
    }

    if (
        !/^\d{4}-\d{2}-\d{2}$/.test(event.date)
    ) {
        throw new Error("Некорректная дата приёма.");
    }

    if (
        !["precise", "unit", "usage"].includes(
            event.trackingMode
        )
    ) {
        throw new Error("Неизвестный режим складского учёта.");
    }

    if (
        event.trackingMode !== "precise" &&
        !Number.isInteger(event.quantityPerIntake)
    ) {
        throw new Error(
            "Для этого режима количество должно быть целым."
        );
    }

    const takenAt = new Date();

    return {
        id: generateId("intake"),
        eventId: event.id,
        scheduleId: event.scheduleId,
        timeId: event.timeId,
        medicationId: event.medicationId,

        scheduledDate: event.date,
        scheduledTime: event.time,

        takenAt: takenAt.toISOString(),

        medicationSnapshot: {
            name: event.medicationName,
            form: event.medicationForm,
            dosage: event.dosage,
            quantity: event.quantityPerIntake,
            unit: event.unit,
            trackingMode: event.trackingMode
        },

        status: "taken"
    };
}

// ================================
// Добавление записи в историю приёма
// ================================

function addMedicationIntakeRecord(data, record) {
    if (
        !data ||
        !data.medicationHistory ||
        typeof data.medicationHistory !== "object" ||
        Array.isArray(data.medicationHistory)
    ) {
        throw new Error(
            "Некорректная структура истории приёма."
        );
    }

    if (
        !record ||
        typeof record !== "object" ||
        Array.isArray(record)
    ) {
        throw new Error("Некорректная запись приёма.");
    }

    if (
        typeof record.id !== "string" ||
        !record.id.trim() ||
        typeof record.eventId !== "string" ||
        !record.eventId.trim()
    ) {
        throw new Error("Отсутствует ID записи или события.");
    }

    if (record.status !== "taken") {
        throw new Error("Некорректный статус приёма.");
    }

    if (
        typeof record.scheduleId !== "string" ||
        !record.scheduleId.trim() ||
        typeof record.timeId !== "string" ||
        !record.timeId.trim() ||
        typeof record.medicationId !== "string" ||
        !record.medicationId.trim()
    ) {
        throw new Error("Некорректная связь с расписанием или лекарством.");
    }

    if (
        typeof record.scheduledDate !== "string" ||
        !/^\d{4}-\d{2}-\d{2}$/.test(record.scheduledDate)
    ) {
        throw new Error("Некорректная дата приёма.");
    }

    if (
        typeof record.scheduledTime !== "string" ||
        !/^([01]\d|2[0-3]):[0-5]\d$/.test(record.scheduledTime)
    ) {
        throw new Error("Некорректное время по расписанию.");
    }

    if (
        typeof record.takenAt !== "string" ||
        Number.isNaN(Date.parse(record.takenAt))
    ) {
        throw new Error("Некорректное фактическое время приёма.");
    }

    const snapshot = record.medicationSnapshot;

    if (
        !snapshot ||
        typeof snapshot !== "object" ||
        Array.isArray(snapshot)
    ) {
        throw new Error("Отсутствует снимок лекарства.");
    }

    for (const field of [
        "name",
        "form",
        "dosage",
        "unit",
        "trackingMode"
    ]) {
        if (
            typeof snapshot[field] !== "string" ||
            !snapshot[field].trim()
        ) {
            throw new Error(
                `Некорректный снимок лекарства: ${field}.`
            );
        }
    }

    if (
        !Number.isFinite(snapshot.quantity) ||
        snapshot.quantity <= 0
    ) {
        throw new Error("Некорректное количество в снимке лекарства.");
    }

    if (
        !["precise", "unit", "usage"].includes(snapshot.trackingMode)
    ) {
        throw new Error("Неизвестный режим складского учёта.");
    }

    if (
        snapshot.trackingMode !== "precise" &&
        !Number.isInteger(snapshot.quantity)
    ) {
        throw new Error("Количество должно быть целым.");
    }

const date = record.scheduledDate;

const allRecords = Object.values(
    data.medicationHistory
).flat();

if (
    data.medicationHistory[date] !== undefined &&
    !Array.isArray(data.medicationHistory[date])
) {
    throw new Error(
        "Повреждена история приёма за указанную дату."
    );
}

    if (allRecords.some(item => item && item.id === record.id)) {
        throw new Error("Запись с таким ID уже существует.");
    }

    if (
        allRecords.some(
            item => item && item.eventId === record.eventId
        )
    ) {
        throw new Error("Этот приём уже записан в историю.");
    }

  if (!data.medicationHistory[date]) {
    data.medicationHistory[date] = [];
  }

    data.medicationHistory[date].push(record);

    return record;
}

// ================================
// Поиск записи приёма по событию
// ================================

function findMedicationIntakeByEvent(data, eventId) {
    if (
        !data ||
        !data.medicationHistory ||
        typeof data.medicationHistory !== "object" ||
        Array.isArray(data.medicationHistory)
    ) {
        throw new Error(
            "Некорректная структура истории приёма."
        );
    }

    if (
        typeof eventId !== "string" ||
        !eventId.trim()
    ) {
        throw new Error("Не указан ID события приёма.");
    }

    for (const records of Object.values(data.medicationHistory)) {
        if (!Array.isArray(records)) {
            throw new Error(
                "Обнаружена повреждённая история приёма."
            );
        }

        const record = records.find(
            item => item && item.eventId === eventId
        );

        if (record) {
            return record;
        }
    }

    return null;
}

// ================================
// Получение статуса приёма лекарства
// ================================

function getMedicationIntakeStatus(data, eventId) {
    const record = findMedicationIntakeByEvent(data, eventId);

    if (!record) {
        return "pending";
    }

    if (record.status === "taken") {
        return "taken";
    }

    if (record.status === "undone") {
        return "undone";
    }

    throw new Error("Неизвестный статус приёма лекарства.");
}

// ================================
// Получение событий со статусами
// ================================

function getMedicationIntakeEventsWithStatus(data, date) {
    const events = getScheduledIntakeEvents(data, date);

    return events.map(event => ({
        ...event,
        status: getMedicationIntakeStatus(data, event.id)
    }));
}

// ================================
// Статистика приёма за день
// ================================

function getDailyIntakeSummary(data, date) {
    const events = getMedicationIntakeEventsWithStatus(data, date);

    const summary = {
        total: events.length,
        taken: 0,
        pending: 0,
        undone: 0
    };

    for (const event of events) {
        if (event.status === "taken") {
            summary.taken++;
        } else if (event.status === "pending") {
            summary.pending++;
        } else if (event.status === "undone") {
            summary.undone++;
        }
    }

  summary.completionPercentage =
    summary.total === 0
        ? 0
        : Math.round((summary.taken / summary.total) * 100);

    return summary;
}

function getMedicationIntakeHistoryByDate(data, date, status = null) {
    if (
        !data ||
        !data.medicationHistory ||
        typeof data.medicationHistory !== "object" ||
        Array.isArray(data.medicationHistory)
    ) {
        throw new Error("Некорректная структура истории приёмов.");
    }

    if (!(date instanceof Date) || Number.isNaN(date.getTime())) {
        throw new Error("Некорректная дата.");
    }

    const allowedStatuses = ["taken", "undone"];

    if (
        status !== null &&
        !allowedStatuses.includes(status)
    ) {
        throw new Error("Некорректный статус фильтра истории.");
    }

    const year = date.getFullYear();
    const month = String(date.getMonth() + 1).padStart(2, "0");
    const day = String(date.getDate()).padStart(2, "0");

    const dateKey = `${year}-${month}-${day}`;

    const records = data.medicationHistory[dateKey];

    if (records === undefined) {
        return [];
    }

    if (!Array.isArray(records)) {
        throw new Error("Некорректный список записей истории.");
    }

    const filteredRecords = status === null
        ? records
        : records.filter(record => record.status === status);

    return filteredRecords.slice().sort((a, b) => {
        return a.scheduledTime.localeCompare(b.scheduledTime);
    });
}

function getMedicationIntakeHistoryByRange(data, startDate, endDate, status = null) {
    if (
        !(startDate instanceof Date) ||
        Number.isNaN(startDate.getTime()) ||
        !(endDate instanceof Date) ||
        Number.isNaN(endDate.getTime())
    ) {
        throw new Error("Некорректный диапазон дат.");
    }

    if (startDate > endDate) {
        throw new Error("Начальная дата позже конечной.");
    }

    const result = [];
    const currentDate = new Date(
        startDate.getFullYear(),
        startDate.getMonth(),
        startDate.getDate()
    );

    const lastDate = new Date(
        endDate.getFullYear(),
        endDate.getMonth(),
        endDate.getDate()
    );

    while (currentDate <= lastDate) {
        const records = getMedicationIntakeHistoryByDate(
            data,
            currentDate,
            status
        );

        result.push(...records);

        currentDate.setDate(currentDate.getDate() + 1);
    }

    return result.sort((a, b) => {
        if (a.scheduledDate !== b.scheduledDate) {
            return a.scheduledDate.localeCompare(b.scheduledDate);
        }

        return a.scheduledTime.localeCompare(b.scheduledTime);
    });
}

function getMedicationIntakeStatistics(data, startDate, endDate) {
    const records = getMedicationIntakeHistoryByRange(
        data,
        startDate,
        endDate
    );

    const statistics = {
        total: records.length,
        taken: 0,
        undone: 0,
        completionPercentage: 0,
        daysWithRecords: 0
    };

    const uniqueDays = new Set();

    for (const record of records) {
        uniqueDays.add(record.scheduledDate);

        if (record.status === "taken") {
            statistics.taken++;
        } else if (record.status === "undone") {
            statistics.undone++;
        }
    }

    statistics.daysWithRecords = uniqueDays.size;

    statistics.completionPercentage =
        statistics.total === 0
            ? 0
            : Math.round(
                (statistics.taken / statistics.total) * 100
            );

    return statistics;
}

function getMedicationIntakeStatisticsByMedication(
    data,
    medicationId,
    startDate,
    endDate
) {
    if (
        typeof medicationId !== "string" ||
        !medicationId.trim()
    ) {
        throw new Error("Некорректный ID лекарства.");
    }

    const records = getMedicationIntakeHistoryByRange(
        data,
        startDate,
        endDate
    ).filter(record => record.medicationId === medicationId);

    const statistics = {
        medicationId,
        total: records.length,
        taken: 0,
        undone: 0,
        completionPercentage: 0,
        daysWithRecords: 0
    };

    const uniqueDays = new Set();

    for (const record of records) {
        uniqueDays.add(record.scheduledDate);

        if (record.status === "taken") {
            statistics.taken++;
        } else if (record.status === "undone") {
            statistics.undone++;
        }
    }

    statistics.daysWithRecords = uniqueDays.size;

    statistics.completionPercentage =
        statistics.total === 0
            ? 0
            : Math.round(
                (statistics.taken / statistics.total) * 100
            );

    return statistics;
}

// ================================
// Поиск складской операции по ID
// ================================

function findInventoryOperationById(data, operationId) {
    if (
        !data ||
        !Array.isArray(data.inventoryHistory)
    ) {
        throw new Error(
            "Некорректная структура складского журнала."
        );
    }

    if (
        typeof operationId !== "string" ||
        !operationId.trim()
    ) {
        throw new Error("Не указан ID складской операции.");
    }

    return data.inventoryHistory.find(
        operation => operation && operation.id === operationId
    ) || null;
}

// ================================
// Отмена подтверждённого приёма
// ================================

function undoMedicationIntake(data, eventId) {
    if (
        !data ||
        !Array.isArray(data.inventory) ||
        !Array.isArray(data.inventoryHistory) ||
        !data.medicationHistory ||
        typeof data.medicationHistory !== "object" ||
        Array.isArray(data.medicationHistory)
    ) {
        throw new Error(
            "Некорректная структура данных приложения."
        );
    }

    const record = findMedicationIntakeByEvent(
        data,
        eventId
    );

    if (!record) {
        throw new Error(
            "Запись подтверждённого приёма не найдена."
        );
    }

    if (record.status !== "taken") {
        throw new Error(
            "Этот приём уже отменён или имеет некорректный статус."
        );
    }

    const originalOperation = data.inventoryHistory.find(
        operation =>
            operation &&
            operation.type === "intake" &&
            operation.intakeEventId === eventId &&
            operation.intakeRecordId === record.id
    );

    if (!originalOperation) {
        throw new Error(
            "Исходная складская операция не найдена."
        );
    }

    const medicationMatches = data.inventory.filter(
        item => item && item.id === record.medicationId
    );

    if (medicationMatches.length !== 1) {
        throw new Error(
            "Не удалось однозначно определить лекарство на складе."
        );
    }

    const medication = medicationMatches[0];

    const undoOperation = createInventoryOperation({
        medicationId: record.medicationId,
        type: "intake_undo",
        quantity: originalOperation.quantity,
        relatedOperationId: originalOperation.id
    });

const previousQuantity = medication.quantity;
const previousUpdatedAt = medication.updatedAt;

const previousStatus = record.status;
const previousUndoneAt = record.undoneAt;
const previousUndoOperationId = record.undoOperationId;

applyInventoryOperation(data, undoOperation);

try {
    record.status = "undone";

    if (record.status !== "undone") {
        throw new Error(
            "Не удалось обновить статус записи приёма."
        );
    }

    record.undoneAt = new Date().toISOString();
    record.undoOperationId = undoOperation.id;
} catch (error) {
    medication.quantity = previousQuantity;
    medication.updatedAt = previousUpdatedAt;

    data.inventoryHistory = data.inventoryHistory.filter(
        operation => operation.id !== undoOperation.id
    );

    record.status = previousStatus;
    record.undoneAt = previousUndoneAt;
    record.undoOperationId = previousUndoOperationId;

    throw error;
}

    return {
        record,
        originalOperation,
        undoOperation,
        medication
    };
}

// ================================
// Подтверждение приёма лекарства
// ================================

function confirmMedicationIntake(data, event) {
    if (
        !data ||
        !Array.isArray(data.inventory) ||
        !Array.isArray(data.inventoryHistory) ||
        !Array.isArray(data.schedules)
    ) {
        throw new Error(
            "Некорректная структура данных приложения."
        );
    }

    if (
        !event ||
        typeof event !== "object" ||
        Array.isArray(event)
    ) {
        throw new Error("Некорректное событие приёма.");
    }

    const existingRecord = findMedicationIntakeByEvent(
        data,
        event.id
    );

    if (existingRecord) {
        throw new Error(
            "Этот приём уже подтверждён."
        );
    }

    const schedule = data.schedules.find(
        item => item && item.id === event.scheduleId
    );

    if (!schedule || schedule.active !== true) {
        throw new Error(
            "Расписание не найдено или отключено."
        );
    }

    const timeEntry = schedule.times.find(
    item => item && item.id === event.timeId
);

const dateParts = event.date.split("-").map(Number);

const eventDate = new Date(
    dateParts[0],
    dateParts[1] - 1,
    dateParts[2]
);

const validDate =
    eventDate.getFullYear() === dateParts[0] &&
    eventDate.getMonth() === dateParts[1] - 1 &&
    eventDate.getDate() === dateParts[2];

if (
    !validDate ||
    !timeEntry ||
    schedule.medicationId !== event.medicationId ||
    timeEntry.time !== event.time ||
    schedule.dosage !== event.dosage ||
    schedule.quantityPerIntake !== event.quantityPerIntake ||
    !schedule.days.includes(getWeekdayNumber(eventDate)) ||
    (
        schedule.startDate &&
        event.date < schedule.startDate
    ) ||
    (
        schedule.endDate &&
        event.date > schedule.endDate
    ) ||
    event.id !== `${schedule.id}:${event.timeId}:${event.date}`
) {
    throw new Error(
        "Событие больше не соответствует актуальному расписанию."
    );
}

    const medicationMatches = data.inventory.filter(
        item => item && item.id === event.medicationId
    );

    if (medicationMatches.length !== 1) {
        throw new Error(
            "Не удалось однозначно определить лекарство на складе."
        );
    }

    const medication = medicationMatches[0];

    if (
        medication.trackingMode !== event.trackingMode ||
        medication.name !== event.medicationName ||
        medication.form !== event.medicationForm ||
        medication.unit !== event.unit
    ) {
        throw new Error(
            "Данные лекарства изменились после формирования события."
        );
    }

    const record = createMedicationIntakeRecord(event);

    const operation = createInventoryOperation({
        medicationId: event.medicationId,
        type: "intake",
        quantity: event.quantityPerIntake,
        intakeEventId: event.id,
        intakeRecordId: record.id
    });

const previousQuantity = medication.quantity;
const previousUpdatedAt = medication.updatedAt;

applyInventoryOperation(data, operation);

try {
    addMedicationIntakeRecord(data, record);
} catch (error) {
    medication.quantity = previousQuantity;
    medication.updatedAt = previousUpdatedAt;

    data.inventoryHistory = data.inventoryHistory.filter(
        item => item.id !== operation.id
    );

    throw error;
}

return {
    record,
    operation,
    medication
};
}

// ================================
// Изменение остатка лекарства
// ================================

function updateInventoryQuantity(
    medication,
    newQuantity
) {

    if (!medication || !medication.id) {
        throw new Error("Лекарство не найдено.");
    }

    if (
        !Number.isFinite(newQuantity) ||
        newQuantity < 0
    ) {
        throw new Error("Некорректное количество.");
    }

    if (
        medication.trackingMode !== "precise" &&
        !Number.isInteger(newQuantity)
    ) {
        throw new Error(
            "Для этого режима разрешены только целые значения."
        );
    }

    medication.quantity = newQuantity;
    medication.updatedAt = new Date().toISOString();

    return medication;

}

// ================================
// Редактирование складского лекарства
// ================================

function updateInventoryMedication(data, medicationId, changes) {
    if (
        !data ||
        !Array.isArray(data.inventory)
    ) {
        throw new Error(
            "Некорректная структура складских данных."
        );
    }

    if (
        typeof medicationId !== "string" ||
        !medicationId.trim()
    ) {
        throw new Error("Не указан ID лекарства.");
    }

    if (
        !changes ||
        typeof changes !== "object" ||
        Array.isArray(changes)
    ) {
        throw new Error("Некорректные данные для редактирования.");
    }

    const medications = data.inventory.filter(
        item => item && item.id === medicationId
    );

    if (medications.length !== 1) {
        throw new Error(
            "Не удалось однозначно определить лекарство на складе."
        );
    }

    const medication = medications[0];

  if (medication.archived === true) {
    throw new Error(
        "Нельзя редактировать архивированное лекарство. Сначала восстановите его из архива."
    );
  }

    const allowedFields = [
        "name",
        "form",
        "unit",
        "warningThreshold"
    ];

    const unknownFields = Object.keys(changes).filter(
        field => !allowedFields.includes(field)
    );

    if (unknownFields.length > 0) {
        throw new Error(
            `Недопустимые поля для редактирования: ${unknownFields.join(", ")}.`
        );
    }

    const updatedValues = {
        name: changes.name ?? medication.name,
        form: changes.form ?? medication.form,
        unit: changes.unit ?? medication.unit,
        warningThreshold:
            changes.warningThreshold ?? medication.warningThreshold
    };

    if (
        typeof updatedValues.name !== "string" ||
        !updatedValues.name.trim()
    ) {
        throw new Error("Некорректное название лекарства.");
    }

    if (
        typeof updatedValues.form !== "string" ||
        !updatedValues.form.trim()
    ) {
        throw new Error("Некорректная форма лекарства.");
    }

    if (
        typeof updatedValues.unit !== "string" ||
        !updatedValues.unit.trim()
    ) {
        throw new Error("Некорректная единица учёта.");
    }

    if (
        !Number.isFinite(updatedValues.warningThreshold) ||
        updatedValues.warningThreshold < 0
    ) {
        throw new Error("Некорректный порог предупреждения.");
    }

    if (
        medication.trackingMode !== "precise" &&
        !Number.isInteger(updatedValues.warningThreshold)
    ) {
        throw new Error(
            "Порог предупреждения должен быть целым числом."
        );
    }

    medication.name = updatedValues.name.trim();
    medication.form = updatedValues.form.trim();
    medication.unit = updatedValues.unit.trim();
    medication.warningThreshold = updatedValues.warningThreshold;
    medication.updatedAt = new Date().toISOString();

    return medication;
}

// ================================
// Архивирование и удаление лекарства
// ================================

function deleteInventoryMedication(data, medicationId) {
    if (
        !data ||
        !Array.isArray(data.inventory) ||
        !Array.isArray(data.schedules) ||
        !Array.isArray(data.inventoryHistory) ||
        !data.medicationHistory ||
        typeof data.medicationHistory !== "object" ||
        Array.isArray(data.medicationHistory)
    ) {
        throw new Error(
            "Некорректная структура данных приложения."
        );
    }

    if (
        typeof medicationId !== "string" ||
        !medicationId.trim()
    ) {
        throw new Error("Не указан ID лекарства.");
    }

    const medications = data.inventory.filter(
        medication =>
            medication &&
            medication.id === medicationId
    );

    if (medications.length !== 1) {
        throw new Error(
            "Не удалось однозначно определить лекарство."
        );
    }

    const medication = medications[0];

    // Запрещаем удаление при наличии активных расписаний
    const activeSchedules = data.schedules.filter(
        schedule =>
            schedule &&
            schedule.medicationId === medicationId &&
            schedule.active === true
    );

    if (activeSchedules.length > 0) {
        throw new Error(
            "Нельзя удалить лекарство с активным расписанием. Сначала отключите расписание."
        );
    }

    // Проверяем историю приёмов
    const hasIntakeHistory = Object.values(
        data.medicationHistory
    ).some(records => {
        if (!Array.isArray(records)) {
            throw new Error(
                "Обнаружена повреждённая история приёма."
            );
        }

        return records.some(
            record =>
                record &&
                record.medicationId === medicationId
        );
    });

    // Проверяем складской журнал
    const hasInventoryHistory = data.inventoryHistory.some(
        operation =>
            operation &&
            operation.medicationId === medicationId
    );

    // При наличии истории архивируем
    const hasScheduleReferences = data.schedules.some(
    schedule =>
        schedule &&
        schedule.medicationId === medicationId
);

if (
    hasIntakeHistory ||
    hasInventoryHistory ||
    hasScheduleReferences
) {
        medication.archived = true;
        medication.archivedAt = new Date().toISOString();
        medication.updatedAt = medication.archivedAt;

        return {
            action: "archived",
            medication
        };
    }

    // Если истории нет — удаляем физически
    data.inventory = data.inventory.filter(
        item => item.id !== medicationId
    );

    return {
        action: "deleted",
        medication
    };
}

// ================================
// Восстановление лекарства из архива
// ================================

function restoreInventoryMedication(data, medicationId) {
    if (
        !data ||
        !Array.isArray(data.inventory)
    ) {
        throw new Error(
            "Некорректная структура склада."
        );
    }

    if (
        typeof medicationId !== "string" ||
        !medicationId.trim()
    ) {
        throw new Error("Не указан ID лекарства.");
    }

    const medications = data.inventory.filter(
        medication =>
            medication &&
            medication.id === medicationId
    );

    if (medications.length !== 1) {
        throw new Error(
            "Не удалось однозначно определить лекарство."
        );
    }

    const medication = medications[0];

    if (medication.archived !== true) {
        throw new Error(
            "Лекарство не находится в архиве."
        );
    }

    const updatedAt = new Date().toISOString();

    medication.archived = false;
    delete medication.archivedAt;
    medication.updatedAt = updatedAt;

    return medication;
}

// ================================
// Определение состояния складского запаса
// ================================

function getInventoryStockStatus(medication) {
    if (
        !medication ||
        typeof medication !== "object"
    ) {
        throw new Error("Некорректные данные лекарства.");
    }

    if (
        !Number.isFinite(medication.quantity) ||
        medication.quantity < 0
    ) {
        throw new Error("Некорректный остаток лекарства.");
    }

    if (
        !Number.isFinite(medication.warningThreshold) ||
        medication.warningThreshold < 0
    ) {
        throw new Error("Некорректный порог предупреждения.");
    }

    if (medication.quantity === 0) {
        return "empty";
    }

    if (
        medication.quantity <= medication.warningThreshold
    ) {
        return "low";
    }

    return "normal";
}

// ================================
// Получение лекарств с низким остатком
// ================================

function getLowStockMedications(data) {
    if (
        !data ||
        !Array.isArray(data.inventory)
    ) {
        throw new Error(
            "Некорректная структура складских данных."
        );
    }

    return data.inventory.filter(medication => {
    if (medication.archived === true) {
        return false;
    }

    const status = getInventoryStockStatus(medication);

    return status === "low" || status === "empty";
});
}

// ================================
// Сводка складских запасов
// ================================

function getInventorySummary(data) {
    if (
        !data ||
        !Array.isArray(data.inventory)
    ) {
        throw new Error(
            "Некорректная структура складских данных."
        );
    }

    const activeMedications = data.inventory.filter(
        medication => medication.archived !== true
    );

    const summary = {
        total: activeMedications.length,
        normal: 0,
        low: 0,
        empty: 0
    };

    for (const medication of activeMedications) {
        const status = getInventoryStockStatus(medication);

        summary[status]++;
    }

    return summary;
}

// ================================
// Получение активных лекарств
// ================================

function getActiveInventoryMedications(data) {
    if (
        !data ||
        !Array.isArray(data.inventory)
    ) {
        throw new Error(
            "Некорректная структура складских данных."
        );
    }

    return data.inventory.filter(
        medication => medication.archived !== true
    );
}

// ================================
// Получение архивных лекарств
// ================================

function getArchivedInventoryMedications(data) {
    if (
        !data ||
        !Array.isArray(data.inventory)
    ) {
        throw new Error(
            "Некорректная структура складских данных."
        );
    }

    return data.inventory.filter(
        medication => medication.archived === true
    );
}

 // ================================
// Применение складской операции
// ================================

function applyInventoryOperation(data, operation) {
    if (
        !data ||
        !Array.isArray(data.inventory) ||
        !Array.isArray(data.inventoryHistory)
    ) {
        throw new Error(
            "Некорректная структура складских данных."
        );
    }

    if (
        !operation ||
        typeof operation !== "object" ||
        Array.isArray(operation)
    ) {
        throw new Error("Некорректная складская операция.");
    }

    if (
        typeof operation.id !== "string" ||
        !operation.id.trim() ||
        typeof operation.medicationId !== "string" ||
        !operation.medicationId.trim()
    ) {
        throw new Error(
            "Некорректный идентификатор операции или лекарства."
        );
    }

    const allowedTypes = [
        "initial",
        "replenishment",
        "manual_adjustment",
        "usage",
        "intake",
        "intake_undo"
    ];

    if (!allowedTypes.includes(operation.type)) {
        throw new Error(
            "Неизвестный тип складской операции."
        );
    }

    if (
        !Number.isFinite(operation.quantity) ||
        operation.quantity <= 0
    ) {
        throw new Error(
            "Количество операции должно быть больше нуля."
        );
    }

    if (
        operation.type === "manual_adjustment" &&
        !["increase", "decrease"].includes(operation.direction)
    ) {
        throw new Error(
            "Некорректное направление корректировки."
        );
    }

  if (operation.type === "intake") {
    if (
        typeof operation.intakeEventId !== "string" ||
        !operation.intakeEventId.trim() ||
        typeof operation.intakeRecordId !== "string" ||
        !operation.intakeRecordId.trim()
    ) {
        throw new Error(
            "Операция приёма не связана с историей."
        );
    }
} else if (
    operation.intakeEventId != null ||
    operation.intakeRecordId != null
) {
    throw new Error(
        "Некорректная связь складской операции с приёмом."
    );
  }

    if (
        operation.type !== "manual_adjustment" &&
        operation.direction !== null &&
        operation.direction !== undefined
    ) {
        throw new Error(
            "Направление допускается только для ручной корректировки."
        );
    }

    if (
        data.inventoryHistory.some(
            item => item && item.id === operation.id
        )
    ) {
        throw new Error(
            "Эта складская операция уже была применена."
        );
    }

  if (
    operation.type === "intake" &&
    data.inventoryHistory.some(
        item =>
            item &&
            item.type === "intake" &&
            item.intakeEventId === operation.intakeEventId
    )
) {
    throw new Error(
        "Это событие приёма уже списано со склада."
    );
  }

  if (operation.type === "intake_undo") {
    if (
        typeof operation.relatedOperationId !== "string" ||
        !operation.relatedOperationId.trim()
    ) {
        throw new Error(
            "Не указана исходная операция приёма."
        );
    }

    const originalOperation = data.inventoryHistory.find(
        item => item && item.id === operation.relatedOperationId
    );

    if (!originalOperation) {
        throw new Error(
            "Исходная операция приёма не найдена."
        );
    }

    if (originalOperation.type !== "intake") {
        throw new Error(
            "Можно отменить только операцию приёма."
        );
    }

    if (
        originalOperation.medicationId !== operation.medicationId
    ) {
        throw new Error(
            "Лекарство не совпадает с исходным приёмом."
        );
    }

    if (originalOperation.quantity !== operation.quantity) {
        throw new Error(
            "Количество отмены не совпадает с исходным приёмом."
        );
    }

    const alreadyUndone = data.inventoryHistory.some(
        item =>
            item &&
            item.type === "intake_undo" &&
            item.relatedOperationId === operation.relatedOperationId
    );

    if (alreadyUndone) {
        throw new Error(
            "Этот приём уже был отменён."
        );
    }
  }

    const medicationMatches = data.inventory.filter(
        item => item && item.id === operation.medicationId
    );

    if (medicationMatches.length === 0) {
        throw new Error("Лекарство не найдено на складе.");
    }

    if (medicationMatches.length > 1) {
        throw new Error(
            "Обнаружены дубликаты лекарства на складе."
        );
    }

    const medication = medicationMatches[0];

  if (
    medication.archived === true &&
    operation.type !== "intake_undo"
) {
    throw new Error(
        "Нельзя выполнять складские операции для архивированного лекарства. Сначала восстановите его из архива."
    );
  }

    if (
        !["precise", "unit", "usage"].includes(
            medication.trackingMode
        )
    ) {
        throw new Error("Некорректный режим складского учёта.");
    }

    if (
        !Number.isFinite(medication.quantity) ||
        medication.quantity < 0
    ) {
        throw new Error("Некорректный текущий остаток.");
    }

    if (
        medication.trackingMode !== "precise" &&
        (
            !Number.isInteger(medication.quantity) ||
            !Number.isInteger(operation.quantity)
        )
    ) {
        throw new Error(
            "Для этого режима разрешены только целые значения."
        );
    }

    let delta = 0;

    switch (operation.type) {
        case "initial":
        case "replenishment":
            delta = operation.quantity;
            break;

        case "manual_adjustment":
            delta = operation.direction === "increase"
                ? operation.quantity
                : -operation.quantity;
            break;

        case "intake":
            if (medication.trackingMode !== "usage") {
                delta = -operation.quantity;
            }
            break;

        case "intake_undo":
            if (medication.trackingMode !== "usage") {
                delta = operation.quantity;
            }
            break;

        case "usage":
            delta = 0;
            break;
    }

    const newQuantity = medication.quantity + delta;

    if (!Number.isFinite(newQuantity)) {
        throw new Error("Некорректный итоговый остаток.");
    }

    if (newQuantity < 0) {
        throw new Error("Недостаточно лекарства на складе.");
    }

    const previousQuantity = medication.quantity;
    const previousUpdatedAt = medication.updatedAt;

    try {
        updateInventoryQuantity(medication, newQuantity);

        data.inventoryHistory.push(operation);
    } catch (error) {
        medication.quantity = previousQuantity;
        medication.updatedAt = previousUpdatedAt;

        throw error;
    }

    return {
        medication,
        operation
    };
}

// ================================
// Пополнение складского остатка
// ================================

function replenishInventoryMedication(
    data,
    medicationId,
    quantity,
    reason = "Пополнение запасов"
) {
    if (
        !data ||
        !Array.isArray(data.inventory) ||
        !Array.isArray(data.inventoryHistory)
    ) {
        throw new Error(
            "Некорректная структура складских данных."
        );
    }

    if (
        typeof medicationId !== "string" ||
        !medicationId.trim()
    ) {
        throw new Error("Не указан ID лекарства.");
    }

    if (
        !Number.isFinite(quantity) ||
        quantity <= 0
    ) {
        throw new Error(
            "Количество пополнения должно быть больше нуля."
        );
    }

    const medications = data.inventory.filter(
        item => item && item.id === medicationId
    );

    if (medications.length !== 1) {
        throw new Error(
            "Не удалось однозначно определить лекарство на складе."
        );
    }

    const medication = medications[0];

    if (
        medication.trackingMode !== "precise" &&
        !Number.isInteger(quantity)
    ) {
        throw new Error(
            "Для этого режима разрешены только целые значения."
        );
    }

    const operation = createInventoryOperation({
        medicationId,
        type: "replenishment",
        quantity,
        reason
    });

    applyInventoryOperation(data, operation);

    return {
        medication,
        operation
    };
}

// ================================
// Ручная корректировка остатка
// ================================

function adjustInventoryMedication(
    data,
    medicationId,
    quantity,
    direction,
    reason
) {
    if (
        !data ||
        !Array.isArray(data.inventory) ||
        !Array.isArray(data.inventoryHistory)
    ) {
        throw new Error(
            "Некорректная структура складских данных."
        );
    }

    if (
        typeof medicationId !== "string" ||
        !medicationId.trim()
    ) {
        throw new Error("Не указан ID лекарства.");
    }

    if (
        !Number.isFinite(quantity) ||
        quantity <= 0
    ) {
        throw new Error(
            "Количество корректировки должно быть больше нуля."
        );
    }

    if (!["increase", "decrease"].includes(direction)) {
        throw new Error(
            "Укажите направление корректировки."
        );
    }

    if (
        typeof reason !== "string" ||
        !reason.trim()
    ) {
        throw new Error(
            "Укажите причину корректировки."
        );
    }

    const medications = data.inventory.filter(
        item => item && item.id === medicationId
    );

    if (medications.length !== 1) {
        throw new Error(
            "Не удалось однозначно определить лекарство на складе."
        );
    }

    const medication = medications[0];

    if (
        medication.trackingMode !== "precise" &&
        !Number.isInteger(quantity)
    ) {
        throw new Error(
            "Для этого режима разрешены только целые значения."
        );
    }

    const operation = createInventoryOperation({
        medicationId,
        type: "manual_adjustment",
        quantity,
        direction,
        reason
    });

    applyInventoryOperation(data, operation);

    return {
        medication,
        operation
    };
}


// ================================
// Создание складской операции
// ================================

function createInventoryOperation({
    medicationId,
    type,
    quantity,
    reason = "",
    direction = null,
    relatedOperationId = null,
    intakeEventId = null,
    intakeRecordId = null
}) {
    const allowedTypes = [
        "initial",
        "replenishment",
        "manual_adjustment",
        "usage",
        "intake",
        "intake_undo"
    ];

    if (
        typeof medicationId !== "string" ||
        !medicationId.trim()
    ) {
        throw new Error("Не указан ID лекарства.");
    }

    if (!allowedTypes.includes(type)) {
        throw new Error("Неизвестный тип операции.");
    }

    if (
        !Number.isFinite(quantity) ||
        quantity <= 0
    ) {
        throw new Error(
            "Количество операции должно быть больше нуля."
        );
    }

    if (
        type === "manual_adjustment" &&
        !["increase", "decrease"].includes(direction)
    ) {
        throw new Error(
            "Укажите направление ручной корректировки."
        );
    }

    if (
        type !== "manual_adjustment" &&
        direction !== null
    ) {
        throw new Error(
            "Направление допускается только для ручной корректировки."
        );
    }

    if (
        type === "intake_undo" &&
        (
            typeof relatedOperationId !== "string" ||
            !relatedOperationId.trim()
        )
    ) {
        throw new Error(
            "Для отмены приёма необходимо указать ID исходной операции."
        );
    }

    if (
        type !== "intake_undo" &&
        relatedOperationId !== null
    ) {
        throw new Error(
            "Связь с исходной операцией допускается только для отмены приёма."
        );
    }

  if (type === "intake") {
    if (
        typeof intakeEventId !== "string" ||
        !intakeEventId.trim() ||
        typeof intakeRecordId !== "string" ||
        !intakeRecordId.trim()
    ) {
        throw new Error(
            "Для приёма необходимо указать ID события и записи истории."
        );
    }
} else if (
    intakeEventId !== null ||
    intakeRecordId !== null
) {
    throw new Error(
        "Связь с событием приёма допускается только для операции intake."
    );
  }

return {
    id: generateId("operation"),
    medicationId,
    type,
    quantity,
    direction,
    relatedOperationId,
    intakeEventId,
    intakeRecordId,
    reason: String(reason).trim(),
    createdAt: new Date().toISOString()
};
}

// Загружаем список лекарств
const savedMedications = localStorage.getItem("medicationsList");

let medications = savedMedications
    ? JSON.parse(savedMedications)
    : defaultMedications;


// Загружаем историю приёма лекарств
const savedHistory = localStorage.getItem("medicationHistory");

let medicationHistory = savedHistory
    ? JSON.parse(savedHistory)
    : {};

// Получаем номер текущего дня недели
function getTodayWeekday() {
    const day = new Date().getDay();

    return day === 0 ? 7 : day;
}

// Расписание: выбранная дата
let selectedScheduleDate = getTodayDate();

// Получаем дату для конкретного дня недели
function getScheduleWeekDates() {

    const today = new Date();
    const currentWeekday = getTodayWeekday();

    // Определяем понедельник текущей недели
    const monday = new Date(today);

    monday.setDate(today.getDate() - currentWeekday + 1);

    const weekDates = [];

    for (let i = 0; i < 7; i++) {

        const date = new Date(monday);

        date.setDate(monday.getDate() + i);

        const year = date.getFullYear();
        const month = String(date.getMonth() + 1).padStart(2, "0");
        const day = String(date.getDate()).padStart(2, "0");

        weekDates.push({
            date: `${year}-${month}-${day}`,
            weekday: i + 1
        });
    }

    return weekDates;
}

  // Отображение дней недели в расписании
function renderScheduleWeek() {

    const container = document.getElementById("scheduleWeekDays");

    if (!container) return;

    const weekDates = getScheduleWeekDates();

    const dayNames = [
        "Пн",
        "Вт",
        "Ср",
        "Чт",
        "Пт",
        "Сб",
        "Вс"
    ];

    container.innerHTML = "";

    weekDates.forEach(function (day) {

        const dayElement = document.createElement("button");

        dayElement.className = "schedule-day";

        // Выбранный день
        if (day.date === selectedScheduleDate) {
            dayElement.classList.add("active");
        }

        // Сегодняшний день
        if (day.date === getTodayDate()) {
            dayElement.classList.add("today");
        }

        const dayNumber = day.date.split("-")[2];

        dayElement.innerHTML = `
            <span class="day-name">${dayNames[day.weekday - 1]}</span>
            <span class="day-number">${dayNumber}</span>
        `;

        dayElement.addEventListener("click", function () {

            selectedScheduleDate = day.date;

            renderScheduleWeek();
            renderScheduleMedications();

        });

        container.appendChild(dayElement);

    });

}

// Отображение лекарств в расписании с группировкой по времени суток
function renderScheduleMedications() {

    const container = document.getElementById("scheduleMedicationList");

    if (!container) return;

    const scheduledMedications = medications.filter(function (medication) {

        return isScheduledOnDate(medication, selectedScheduleDate);

    });

    container.innerHTML = "";

    if (scheduledMedications.length === 0) {

        container.innerHTML = `
            <div class="empty-state">
                <p>На этот день лекарств нет</p>
            </div>
        `;

        return;
    }

    // Сортируем лекарства по времени
    scheduledMedications.sort(function (a, b) {

        return a.time.localeCompare(b.time);

    });

    // Группы времени суток
    const medicationGroups = {
        morning: [],
        day: [],
        evening: [],
        night: []
    };

    // Распределяем лекарства по группам
    scheduledMedications.forEach(function (medication) {

        const period = getTimePeriod(medication.time);

        medicationGroups[period].push(medication);

    });

    // Названия и иконки групп
    const periodSettings = {
        morning: {
            title: "Утро",
            icon: "🌅"
        },
        day: {
            title: "День",
            icon: "☀️"
        },
        evening: {
            title: "Вечер",
            icon: "🌙"
        },
        night: {
            title: "Ночь",
            icon: "🌃"
        }
    };

    // Создаём группы
    Object.keys(medicationGroups).forEach(function (period) {

        const group = medicationGroups[period];

        // Пропускаем пустые группы
        if (group.length === 0) return;

        const settings = periodSettings[period];

        const groupSection = document.createElement("section");

        groupSection.className = "schedule-medication-group";

        groupSection.innerHTML = `
            <div class="schedule-group-header">
                <h3>
                    ${settings.icon} ${settings.title}
                </h3>

                <span class="schedule-group-count">
                    ${group.length}
                </span>
            </div>

            <div class="schedule-group-medications"></div>
        `;

        const groupContainer = groupSection.querySelector(
            ".schedule-group-medications"
        );

        // Создаём карточки лекарств
        group.forEach(function (medication) {

            const card = document.createElement("div");

            card.className = "schedule-medication-card";

const dayHistory = medicationHistory[selectedScheduleDate] || {};

const isTaken = dayHistory[medication.id] === true;

card.innerHTML = `
    <div class="schedule-medication-icon">
        💊
    </div>

    <div class="schedule-medication-info">

        <div class="schedule-medication-name">
            ${medication.name}
        </div>

        <div class="schedule-medication-dosage">
            ${medication.dosage}
        </div>

    </div>

    <div class="schedule-medication-time">
        ${medication.time}
    </div>

    <button
        class="schedule-taken-button ${isTaken ? "done" : ""}"
        onclick="toggleScheduledMedication(${medication.id})"
    >
        ${isTaken ? "✓" : "Принять"}
    </button>
`;

            groupContainer.appendChild(card);

        });

        container.appendChild(groupSection);

    });

}


// Проверяем, назначено ли лекарство на указанную дату
function isScheduledOnDate(medication, dateString) {

    const date = new Date(dateString + "T00:00:00");

    // Проверяем дату начала приёма
    if (medication.startDate) {
        const startDate = new Date(medication.startDate + "T00:00:00");

        if (date < startDate) {
            return false;
        }
    }

    // Проверяем дату окончания приёма
    if (medication.endDate) {
        const endDate = new Date(medication.endDate + "T00:00:00");

        if (date > endDate) {
            return false;
        }
    }

    // Получаем день недели
    const weekday = date.getDay() === 0
        ? 7
        : date.getDay();

    // Если расписание отсутствует, считаем препарат ежедневным
    const days = medication.days || [1, 2, 3, 4, 5, 6, 7];

    return days.includes(weekday);

}


// Проверяем расписание на сегодня
function isScheduledToday(medication) {

    const today = getTodayDate();

    return isScheduledOnDate(medication, today);

}

// Определяем период суток по времени приёма
function getTimePeriod(time) {
    const hour = Number(time.split(":")[0]);

    if (hour >= 5 && hour < 12) {
        return "morning";
    }

    if (hour >= 12 && hour < 18) {
        return "day";
    }

    if (hour >= 18 && hour < 24) {
        return "evening";
    }

    return "night";
}

// Получаем дату в формате YYYY-MM-DD
function getTodayDate() {

    const now = new Date();

    const year = now.getFullYear();

    const month = String(now.getMonth() + 1).padStart(2, "0");

    const day = String(now.getDate()).padStart(2, "0");

  return `${year}-${month}-${day}`;

}

// Получаем историю сегодняшнего дня
function getTodayHistory() {

    const today = getTodayDate();

    // Если сегодняшней истории нет — создаём её
    if (!medicationHistory[today]) {

        medicationHistory[today] = {};

    }

    return medicationHistory[today];

}

// Сохраняем всю историю
function saveHistory() {

    localStorage.setItem(
        "medicationHistory",
        JSON.stringify(medicationHistory)
    );

}

// Сохраняем список лекарств
function saveMedications() {

    localStorage.setItem(
        "medicationsList",
        JSON.stringify(medications)
    );

}

// Отображаем лекарства
function renderMedications() {

    const medicationList =
        document.getElementById("medicationList");

    medicationList.innerHTML = "";

    const todayHistory = getTodayHistory();

    const todayMedications =
        medications.filter(isScheduledToday);

    // Группируем лекарства по времени суток
    const medicationGroups = {
        morning: [],
        day: [],
        evening: [],
        night: []
    };

    // Распределяем лекарства по группам
    todayMedications.forEach(medication => {

        const period = getTimePeriod(medication.time);

        medicationGroups[period].push(medication);

    });

    // Настройки отображения групп
    const periodSettings = {
        morning: {
            title: "Утро",
            icon: "🌅"
        },
        day: {
            title: "День",
            icon: "☀️"
        },
        evening: {
            title: "Вечер",
            icon: "🌙"
        },
        night: {
            title: "Ночь",
            icon: "🌃"
        }
    };

    // Формируем HTML каждой группы
    Object.keys(medicationGroups).forEach(period => {

        const group = medicationGroups[period];

        // Пропускаем пустые группы
        if (group.length === 0) return;

        const settings = periodSettings[period];

      // Подсчитываем принятые лекарства в группе
const takenCount = group.filter(medication =>
    todayHistory[medication.id] === true
).length;

const totalCount = group.length;

const progressPercentage =
    totalCount > 0
        ? (takenCount / totalCount) * 100
        : 0;

        const groupSection = document.createElement("section");

        groupSection.className = "medication-group";

        groupSection.innerHTML = `
    <div class="group-header">

        <h3 class="group-title">
            ${settings.icon} ${settings.title}
        </h3>

        <span class="group-progress">
            ${takenCount} из ${totalCount}
        </span>

    </div>

    <div class="group-progress-bar">
        <div
            class="group-progress-fill"
            style="width: ${progressPercentage}%"
        ></div>
    </div>

    <div class="group-medications"></div>
`;

        const groupContainer =
            groupSection.querySelector(".group-medications");

        group.forEach(medication => {

            const isTaken =
                todayHistory[medication.id] === true;

            const card =
                createMedicationCard(medication, isTaken);

            groupContainer.appendChild(card);

        });

        medicationList.appendChild(groupSection);

    });

    updateProgress();

}

// Создаём HTML карточки лекарства
function createMedicationCard(medication, isTaken) {

    const card = document.createElement("div");

    card.className = "medication";

    card.innerHTML = `
        <div class="med-icon">💊</div>

        <div class="med-info">

            <div class="med-name">
                ${medication.name}
            </div>

            <div class="med-details">
                ${medication.time} · ${medication.dosage}
            </div>

        </div>

        <button
            class="taken-button ${isTaken ? "done" : ""}"
            onclick="toggleMedication(${medication.id})"
        >
            ${isTaken ? "✓ Принято" : "Принять"}
        </button>

        <div class="med-actions">

            <button
                class="edit-button"
                onclick="editMedication(${medication.id})"
                title="Редактировать"
            >
                ✏️
            </button>

            <button
                class="delete-button"
                onclick="deleteMedication(${medication.id})"
                title="Удалить"
            >
                🗑️
            </button>

        </div>
    `;

    return card;
}

// Отмечаем приём лекарства
function toggleMedication(id) {

    const todayHistory = getTodayHistory();

    // Если принято — отменяем отметку.
    // Если не принято — отмечаем.
    todayHistory[id] = !todayHistory[id];

    saveHistory();

    renderMedications();

}

// Отмечаем приём лекарства из расписания
function toggleScheduledMedication(id) {

    // Получаем историю выбранной даты
    if (!medicationHistory[selectedScheduleDate]) {

        medicationHistory[selectedScheduleDate] = {};

    }

    const dayHistory = medicationHistory[selectedScheduleDate];

    // Переключаем статус приёма
    dayHistory[id] = !dayHistory[id];

    // Сохраняем историю
    saveHistory();

    // Обновляем расписание
    renderScheduleMedications();

    // Если выбрана сегодняшняя дата — обновляем главную
    if (selectedScheduleDate === getTodayDate()) {

        renderMedications();

    }

}
        // Обновляем прогресс
function updateProgress() {

    const todayHistory = getTodayHistory();

    // Лекарства, назначенные на сегодня
const todayMedications = medications.filter(isScheduledToday);

// Группируем лекарства по времени суток
const medicationGroups = {
    morning: [],
    day: [],
    evening: [],
    night: []
};

// Распределяем лекарства по группам
todayMedications.forEach(medication => {
    const period = getTimePeriod(medication.time);

    medicationGroups[period].push(medication);
});

// Настройки отображения групп
const periodSettings = {
    morning: {
        title: "Утро",
        icon: "🌅"
    },
    day: {
        title: "День",
        icon: "☀️"
    },
    evening: {
        title: "Вечер",
        icon: "🌙"
    },
    night: {
        title: "Ночь",
        icon: "🌃"
    }
};

  // HTML для групп лекарств
let groupedHTML = "";

const total = todayMedications.length;

// Считаем только отмеченные препараты из сегодняшнего расписания
const taken = todayMedications.filter(function (medication) {
    return todayHistory[medication.id] === true;
}).length;

    document.getElementById("progressNumbers").textContent =
        `${taken} из ${total}`;

    const percentage = total === 0
        ? 0
        : (taken / total) * 100;

    document.getElementById("progressFill").style.width =
        percentage + "%";

}

        // Запуск приложения
        renderMedications();


// Переключение вкладок
function switchPage(pageId, navElement) {

    // Скрываем все страницы
    document.querySelectorAll(".page").forEach(function (page) {

        page.classList.remove("active");

    });

    // Показываем нужную страницу
    document.getElementById(pageId).classList.add("active");

    // Убираем активность со всех кнопок навигации
    document.querySelectorAll(".nav-item").forEach(function (item) {

        item.classList.remove("active");

    });

    // Активируем выбранную кнопку
    navElement.classList.add("active");

    // Если открыта история — обновляем её
    if (pageId === "historyPage") {

        renderHistory();

    }
  
  if (pageId === "schedulePage") {
    renderScheduleWeek();
    renderScheduleMedications();
  }

}

// Отображаем историю за выбранную дату

function renderHistory() {

    const dateInput = document.getElementById("historyDate");

    // Если дата не выбрана — используем сегодняшнюю
    if (!dateInput.value) {
        dateInput.value = getTodayDate();
    }

    const selectedDate = dateInput.value;

    const dayHistory = medicationHistory[selectedDate] || {};

    const list = document.getElementById("historyMedicationList");

    list.innerHTML = "";

// Оставляем только препараты, назначенные на выбранную дату
const scheduledMedications = medications.filter(function (medication) {

    return isScheduledOnDate(medication, selectedDate);

});

    let takenCount = 0;

    const total = scheduledMedications.length;

    scheduledMedications.forEach(function (medication) {

        const isTaken = dayHistory[medication.id] === true;

        if (isTaken) {
            takenCount++;
        }

        const card = document.createElement("div");

        card.className = "medication";

        card.innerHTML = `
            <div class="med-icon">💊</div>

            <div class="med-info">

                <div class="med-name">
                    ${medication.name}
                </div>

                <div class="med-details">
                    ${medication.time} · ${medication.dosage}
                </div>

                <div class="history-status ${isTaken ? "taken" : "not-taken"}">
                    ${isTaken ? "Принято" : "Не отмечено"}
                </div>

            </div>

            <div class="history-button ${isTaken ? "taken" : "not-taken"}">
                ${isTaken ? "✓" : "—"}
            </div>
        `;

        list.appendChild(card);

    });

    // Обновляем статистику
    document.getElementById("historyProgressNumbers").textContent =
        `${takenCount} из ${total}`;

    const percentage = total === 0
        ? 0
        : (takenCount / total) * 100;

    document.getElementById("historyProgressFill").style.width =
        percentage + "%";

}



// Слушаем изменение даты
document.getElementById("historyDate").addEventListener(
    "change",
    renderHistory
);


// Получаем выбранные дни недели из формы
function getSelectedDays() {

    const checkboxes = document.querySelectorAll(
        'input[name="medicationDay"]:checked'
    );

    return Array.from(checkboxes).map(function (checkbox) {

        return Number(checkbox.value);

    });

}
// Открываем форму добавления
function openMedicationForm() {

    document.getElementById("medicationForm").reset();
    // По умолчанию выбираем все дни недели
document.querySelectorAll('input[name="medicationDay"]').forEach(
    function (checkbox) {

        checkbox.checked = true;

    }
);

    document.getElementById("medicationId").value = "";

    document.getElementById("modalTitle").textContent =
        "Новое лекарство";

    document.getElementById("medicationModal").classList.add("open");

}


// Закрываем форму
function closeMedicationForm() {

    document.getElementById("medicationModal").classList.remove("open");

}


// Редактируем препарат
function editMedication(id) {

    const medication = medications.find(function (item) {
        return item.id === id;
    });

    if (!medication) {
        return;
    }

  if (!medication.days) {

    medication.days = [1, 2, 3, 4, 5, 6, 7];

  }

  saveMedications();

    document.getElementById("medicationId").value =
        medication.id;

    document.getElementById("medicationName").value =
        medication.name;

    document.getElementById("medicationDosage").value =
        medication.dosage;

    document.getElementById("medicationTime").value =
        medication.time;

  document.getElementById("medicationStartDate").value =
    medication.startDate || "";

document.getElementById("medicationEndDate").value =
    medication.endDate || "";

  // Отображаем сохранённые дни приёма
document.querySelectorAll('input[name="medicationDay"]').forEach(
    function (checkbox) {

        checkbox.checked = medication.days.includes(
            Number(checkbox.value)
        );

    }
);

    document.getElementById("modalTitle").textContent =
        "Редактирование";

    document.getElementById("medicationModal").classList.add("open");

}


// Удаляем препарат
function deleteMedication(id) {

    const medication = medications.find(function (item) {
        return item.id === id;
    });

    if (!medication) {
        return;
    }

    const confirmed = confirm(
        `Удалить препарат "${medication.name}"?`
    );

    if (!confirmed) {
        return;
    }

    medications = medications.filter(function (item) {
        return item.id !== id;
    });

    saveMedications();

    renderMedications();

    if (document.getElementById("historyPage").classList.contains("active")) {
        renderHistory();
    }

}


// Обрабатываем сохранение формы
document.getElementById("medicationForm").addEventListener(
    "submit",
    function (event) {

        event.preventDefault();

        const id = document.getElementById("medicationId").value;

        const name = document.getElementById("medicationName").value.trim();

        const dosage = document.getElementById("medicationDosage").value.trim();

        const time = document.getElementById("medicationTime").value;

      const startDate = document.getElementById("medicationStartDate").value;

const endDate = document.getElementById("medicationEndDate").value;

      // Получаем выбранные дни недели
const days = getSelectedDays();

if (!name || !dosage || !time || days.length === 0) {

    if (days.length === 0) {
        alert("Выберите хотя бы один день приёма");
    }

    return;

}
// Проверяем корректность периода курса
if (endDate && !startDate) {

    alert("Укажите дату начала курса");

    return;

}

if (startDate && endDate && startDate > endDate) {

    alert("Дата окончания не может быть раньше даты начала");

    return;

}

        // Редактирование существующего препарата
        if (id) {

            const medication = medications.find(function (item) {
                return item.id === Number(id);
            });

            if (medication) {

                medication.name = name;
                medication.dosage = dosage;
                medication.time = time;
                medication.days = days;

                medication.startDate = startDate;
                medication.endDate = endDate;

            }

        } else {

            // Создание нового препарата
const newMedication = {

    id: Date.now(),

    name: name,

    dosage: dosage,

    time: time,

    days: days,

  startDate: startDate,

endDate: endDate

};

            medications.push(newMedication);

        }

        // Сортируем по времени
        medications.sort(function (a, b) {

            return a.time.localeCompare(b.time);

        });

        saveMedications();

        renderMedications();

        closeMedicationForm();

    }
);
