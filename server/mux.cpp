#include "mux.h"

#include <string.h>

#include "constants/command.h"
#include "handlers/handlers.h"

static const MuxEntry MUX_ENTRIES[] = {
    { CMD_REGISTER,          ROLE_GUEST,         handle_register },
    { CMD_LOGIN,             ROLE_GUEST,         handle_login },
    { CMD_LOGOUT,            ROLE_AUTHENTICATED, handle_logout },
    { CMD_GET_NOTIFICATIONS, ROLE_CUSTOMER,      handle_get_notifications },
};

const Mux MUX = { MUX_ENTRIES, sizeof MUX_ENTRIES / sizeof MUX_ENTRIES[0] };

const MuxEntry *mux_find(const Mux *mux, const char *command) {
    for (size_t i = 0; i < mux->count; i++) {
        if (strcmp(mux->entries[i].command, command) == 0) return &mux->entries[i];
    }
    return NULL;
}
