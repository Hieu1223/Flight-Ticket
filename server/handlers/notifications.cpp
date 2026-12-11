#include "handlers/handlers.h"

#include "constants/message.h"
#include "persistents/db.h"

void handle_get_notifications(const Request *req, Response *resp, Session *session) {
    (void)req;

    NotificationList list;
    if (db_notifications_list(session->userId, &list) != 0) {
        response_fail(resp, CODE_E_INTERNAL);
        return;
    }

    Json *notifications = json_new_array();
    for (size_t i = 0; i < list.count; i++) {
        Json *item = json_new_object();
        json_set(item, KEY_MESSAGE, json_new_string(list.messages[i]));
        json_push(notifications, item);
    }
    db_notifications_free(&list);

    Json *data = json_new_object();
    json_set(data, KEY_NOTIFICATIONS, notifications);
    resp->data = data;
    resp->code = CODE_OK;
}
