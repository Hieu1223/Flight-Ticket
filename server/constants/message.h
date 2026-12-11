#ifndef CONSTANTS_MESSAGE_H
#define CONSTANTS_MESSAGE_H

#define CODE_OK                  "OK"
#define CODE_E_VALIDATION        "E_VALIDATION"
#define CODE_E_BAD_JSON          "E_BAD_JSON"
#define CODE_E_UNKNOWN_TYPE      "E_UNKNOWN_TYPE"
#define CODE_E_ALREADY_LOGGED_IN "E_ALREADY_LOGGED_IN"
#define CODE_E_NOT_AUTHENTICATED "E_NOT_AUTHENTICATED"
#define CODE_E_FORBIDDEN         "E_FORBIDDEN"
#define CODE_E_BAD_CREDENTIALS   "E_BAD_CREDENTIALS"
#define CODE_E_USERNAME_TAKEN    "E_USERNAME_TAKEN"
#define CODE_E_INTERNAL          "E_INTERNAL"

#define FIELD_TYPE       "type"
#define FIELD_ID         "id"
#define FIELD_SESSION_ID "sessionId"
#define FIELD_DATA       "data"
#define FIELD_ENVELOPE   "envelope"
#define FIELD_FRAME      "frame"
#define FIELD_USERNAME   "username"
#define FIELD_PASSWORD   "password"
#define FIELD_EMAIL      "email"

#define KEY_USER_ID       "userId"
#define KEY_USERNAME      "username"
#define KEY_BALANCE       "balance"
#define KEY_MESSAGE       "message"
#define KEY_NOTIFICATIONS "notifications"

#define MAX_FRAME_BYTES     16384
#define MAX_TYPE_LEN        32
#define MAX_ID_LEN          31
#define MAX_SESSION_ID_LEN  47
#define MAX_USER_ID_LEN     39
#define USERNAME_MIN_LEN    3
#define USERNAME_MAX_LEN    32
#define EMAIL_MAX_LEN       254
#define RESERVED_USERNAME   "admin"
#define DEFAULT_BALANCE     5000000

#endif
