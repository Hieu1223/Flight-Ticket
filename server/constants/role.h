#ifndef CONSTANTS_ROLE_H
#define CONSTANTS_ROLE_H

typedef enum Role {
    ROLE_GUEST         = 1 << 0, /* connected, not logged in */
    ROLE_AUTHENTICATED = 1 << 1, /* pseudo flag: any logged-in role */
    ROLE_CUSTOMER      = 1 << 2,
    ROLE_ADMIN         = 1 << 3
} Role;

#define ROLE_LOGGED_IN (ROLE_CUSTOMER | ROLE_ADMIN)

#endif
