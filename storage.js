const MEDICATION_DATABASE = "medication-tracker.sqlite";
const MEDICATION_SCHEMA_VERSION = 2;
const MEDICATION_PREFERENCES_SCHEMA = `
    BEGIN;
    CREATE TABLE preferences (
        singleton INTEGER PRIMARY KEY CHECK (singleton = 1),
        payload TEXT NOT NULL CHECK (json_valid(payload))
    );
    CREATE TABLE sent_reminders (event_id TEXT PRIMARY KEY, day TEXT NOT NULL);
    PRAGMA user_version = ${MEDICATION_SCHEMA_VERSION};
    COMMIT;
`;

const MEDICATION_SCHEMA = `
    CREATE TABLE state (singleton INTEGER PRIMARY KEY CHECK (singleton = 1),
                        revision INTEGER NOT NULL);
    INSERT INTO state VALUES (1, 0);

    CREATE TABLE inventory (
        position INTEGER PRIMARY KEY, id TEXT NOT NULL UNIQUE,
        payload TEXT NOT NULL CHECK (json_valid(payload))
    );
    CREATE TABLE schedules (
        position INTEGER PRIMARY KEY, id TEXT NOT NULL UNIQUE,
        medication_id TEXT NOT NULL REFERENCES inventory(id),
        payload TEXT NOT NULL CHECK (json_valid(payload))
    );
    CREATE TABLE intake_dates (position INTEGER PRIMARY KEY, day TEXT NOT NULL UNIQUE);
    CREATE TABLE intake_history (
        day TEXT NOT NULL REFERENCES intake_dates(day), position INTEGER NOT NULL,
        id TEXT NOT NULL UNIQUE, event_id TEXT NOT NULL UNIQUE,
        payload TEXT NOT NULL CHECK (json_valid(payload)),
        PRIMARY KEY (day, position)
    );
    CREATE TABLE inventory_history (
        position INTEGER PRIMARY KEY, id TEXT NOT NULL UNIQUE,
        medication_id TEXT NOT NULL REFERENCES inventory(id),
        payload TEXT NOT NULL CHECK (json_valid(payload))
    );
    CREATE TABLE legacy_storage (key TEXT PRIMARY KEY, value TEXT NOT NULL);
    ${MEDICATION_PREFERENCES_SCHEMA}
`;

function readMedicationRows(database, sql, parameters = []) {
    return database.exec(sql, parameters)[0]?.values ?? [];
}

function readMedicationData(database) {
    const data = createNewDataStructure();
    for (const table of ["inventory", "schedules"]) {
        data[table] = readMedicationRows(database, `SELECT payload FROM ${table} ORDER BY position`)
            .map(([payload]) => JSON.parse(payload));
    }
    data.inventoryHistory = readMedicationRows(database, "SELECT payload FROM inventory_history ORDER BY position")
        .map(([payload]) => JSON.parse(payload));
    for (const [day] of readMedicationRows(database, "SELECT day FROM intake_dates ORDER BY position")) {
        data.medicationHistory[day] = [];
    }
    for (const [day, payload] of readMedicationRows(database, "SELECT day, payload FROM intake_history ORDER BY day, position")) {
        data.medicationHistory[day].push(JSON.parse(payload));
    }
    const preferences = readMedicationRows(database, "SELECT payload FROM preferences WHERE singleton = 1")[0];
    if (preferences) data.preferences = JSON.parse(preferences[0]);
    validateNewDataStructure(data);
    return data;
}

function writeMedicationData(database, data, revision, clearLegacy = false) {
    validateNewDataStructure(data);
    database.run("BEGIN");
    try {
        database.run(`
            DELETE FROM inventory_history;
            DELETE FROM intake_history;
            DELETE FROM intake_dates;
            DELETE FROM schedules;
            DELETE FROM inventory;
        `);
        if (clearLegacy) database.run("DELETE FROM legacy_storage; DELETE FROM sent_reminders;");
        data.inventory.forEach((item, position) => {
            database.run("INSERT INTO inventory VALUES (?, ?, ?)", [position, item.id, JSON.stringify(item)]);
        });
        data.schedules.forEach((item, position) => {
            database.run("INSERT INTO schedules VALUES (?, ?, ?, ?)",
                [position, item.id, item.medicationId, JSON.stringify(item)]);
        });
        Object.entries(data.medicationHistory).forEach(([day, records], datePosition) => {
            database.run("INSERT INTO intake_dates VALUES (?, ?)", [datePosition, day]);
            records.forEach((item, position) => {
                database.run("INSERT INTO intake_history VALUES (?, ?, ?, ?, ?)",
                    [day, position, item.id, item.eventId, JSON.stringify(item)]);
            });
        });
        data.inventoryHistory.forEach((item, position) => {
            database.run("INSERT INTO inventory_history VALUES (?, ?, ?, ?)",
                [position, item.id, item.medicationId, JSON.stringify(item)]);
        });
        if (data.preferences) {
            database.run("INSERT OR REPLACE INTO preferences VALUES (1, ?)", [JSON.stringify(data.preferences)]);
        } else {
            database.run("DELETE FROM preferences");
        }
        database.run("UPDATE state SET revision = ? WHERE singleton = 1", [revision]);
        database.run("COMMIT");
    } catch (error) {
        database.run("ROLLBACK");
        throw error;
    }
}

async function openMedicationStorage() {
    if (location.protocol === "file:" || !navigator.storage?.getDirectory || !navigator.locks) {
        throw new Error("Для SQLite откройте приложение в современном браузере через HTTPS или localhost.");
    }

    const SQL = await initSqlJs({ locateFile: file => `vendor/sql.js/dist/${file}` });
    const directory = await navigator.storage.getDirectory();
    const withLock = operation => navigator.locks.request(MEDICATION_DATABASE, operation);

    async function openDatabase() {
        let handle;
        try {
            handle = await directory.getFileHandle(MEDICATION_DATABASE);
        } catch (error) {
            if (error.name === "NotFoundError") return null;
            throw error;
        }
        const file = await handle.getFile();
        if (file.size === 0) return null;

        const database = new SQL.Database(new Uint8Array(await file.arrayBuffer()));
        try {
            const version = readMedicationRows(database, "PRAGMA user_version")[0][0];
            if (version === 1) {
                database.run(MEDICATION_PREFERENCES_SCHEMA);
                await persist(database);
            } else if (version !== MEDICATION_SCHEMA_VERSION) {
                throw new Error("Неподдерживаемая версия файла SQLite.");
            }
            database.run("PRAGMA foreign_keys = ON");
            return database;
        } catch (error) {
            database.close();
            throw error;
        }
    }

    async function persist(database) {
        const bytes = database.export();
        const handle = await directory.getFileHandle(MEDICATION_DATABASE, { create: true });
        const writable = await handle.createWritable();
        try {
            await writable.write(bytes);
            await writable.close();
        } catch (error) {
            await writable.abort().catch(() => {});
            throw error;
        }
    }

    function getRevision(database) {
        const revision = readMedicationRows(database, "SELECT revision FROM state WHERE singleton = 1")[0]?.[0];
        if (!Number.isSafeInteger(revision) || revision < 0) {
            throw new Error("Некорректная ревизия SQLite.");
        }
        return revision;
    }

    return withLock(async () => {
        let database = await openDatabase();
        let data;
        let revision;
        try {
            if (!database) {
                const saved = localStorage.getItem("medicationAppDataV2");
                const initialData = saved === null ? createNewDataStructure() : JSON.parse(saved);
                database = new SQL.Database();
                database.run("PRAGMA foreign_keys = ON");
                database.run(MEDICATION_SCHEMA);
                writeMedicationData(database, initialData, 0);
                for (const key of ["medicationsList", "medicationHistory", "medicationDataVersion", "medicationBackup"]) {
                    const value = localStorage.getItem(key);
                    if (value !== null) database.run("INSERT INTO legacy_storage VALUES (?, ?)", [key, value]);
                }
                await persist(database);
            }
            data = readMedicationData(database);
            revision = getRevision(database);
        } finally {
            database?.close();
        }

        return {
            data,
            read() {
                return withLock(async () => {
                    const latest = await openDatabase();
                    if (!latest) throw new Error("Файл SQLite недоступен.");
                    try {
                        return readMedicationData(latest);
                    } finally {
                        latest.close();
                    }
                });
            },
            sendReminders(getDueEvents, send) {
                return withLock(async () => {
                    const latest = await openDatabase();
                    if (!latest) return;
                    try {
                        const data = readMedicationData(latest);
                        if (!data.preferences?.remindersEnabled) return;
                        const due = getDueEvents(data);
                        let changed = false;
                        let deliveryError;
                        for (const event of due) {
                            if (readMedicationRows(latest, "SELECT 1 FROM sent_reminders WHERE event_id = ?", [event.id]).length) continue;
                            try {
                                await send(event);
                            } catch (error) {
                                deliveryError ??= error;
                                continue;
                            }
                            latest.run("INSERT INTO sent_reminders VALUES (?, ?)", [event.id, event.date]);
                            changed = true;
                        }
                        if (changed) {
                            latest.run("DELETE FROM sent_reminders WHERE day < date('now', 'localtime', '-1 day')");
                            await persist(latest);
                        }
                        if (deliveryError) throw deliveryError;
                    } finally {
                        latest.close();
                    }
                });
            },
            save(nextData, { clearLegacy = false } = {}) {
                return withLock(async () => {
                    const latest = await openDatabase();
                    try {
                        if (!latest || getRevision(latest) !== revision) {
                            throw new Error("Хранилище изменилось. Обновите страницу перед повторной попыткой.");
                        }
                        writeMedicationData(latest, nextData, revision + 1, clearLegacy);
                        await persist(latest);
                        revision += 1;
                    } finally {
                        latest?.close();
                    }
                });
            }
        };
    });
}
