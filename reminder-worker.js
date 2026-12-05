self.addEventListener("notificationclick", event => {
    event.notification.close();
    event.waitUntil((async () => {
        const scope = self.registration.scope;
        const windows = await self.clients.matchAll({ type: "window", includeUncontrolled: true });
        const app = windows.find(client => client.url === scope || client.url === new URL("index.html", scope).href);
        return app ? app.focus() : self.clients.openWindow(scope);
    })());
});
