#ifndef CONSTANTS_COMMAND_H
#define CONSTANTS_COMMAND_H

#define CMD_REGISTER          "REGISTER"
#define CMD_LOGIN             "LOGIN"
#define CMD_LOGOUT            "LOGOUT"
#define CMD_GET_NOTIFICATIONS "GET_NOTIFICATIONS"

/* Sent by the server right after a connection is accepted. */
#define CMD_CONNECT           "CONNECT"

#define RESP_SUFFIX           "_RESP"
#define TYPE_ERROR_RESP       "ERROR_RESP"

#endif
