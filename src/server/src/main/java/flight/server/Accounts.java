package flight.server;

import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.HexFormat;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import static flight.server.Wire.*;

final class Accounts {
    record User(String id,String name,boolean admin) {}
    record Auth(User user,JsonObject reply) {}

    private final Database database;

    Accounts(Database database) {
        this.database=database;
        var password=env("FLIGHT_ADMIN_PASSWORD","");
        if(!password.isEmpty()&&!child(database.read(),"users").has("admin")) {
            if(password.length()<8||password.length()>128) throw invalid("Administrator password");
            var admin=create("admin",env("FLIGHT_ADMIN_EMAIL","admin@localhost"),password,true);
            database.transact(state->{child(state,"users").add("admin",admin);return null;});
        }
    }

    Auth register(JsonObject request) {
        var name=text(request,"username",32);
        var email=text(request,"email",120);
        var password=text(request,"password",128);
        if(name.equals("admin")) throw error(409,"E_USERNAME_TAKEN");
        if(!name.matches("[a-zA-Z0-9_-]{3,32}")) throw invalid("username");
        if(!email(email)) throw invalid("email");
        if(password.getBytes(StandardCharsets.UTF_8).length<8) throw invalid("password");
        var account=create(name,email,password,false);
        return database.transact(state->{
            var users=child(state,"users");
            if(users.has(name)) throw error(409,"E_USERNAME_TAKEN");
            users.add(name,account);
            return identity(account);
        });
    }

    Auth login(JsonObject request) {
        var name=text(request,"username",32);
        var password=text(request,"password",128);
        var account=child(child(database.read(),"users"),name);
        if(account==null || !MessageDigest.isEqual(derive(password,str(account,"salt")),
                HexFormat.of().parseHex(str(account,"hash")))) throw error(401,"E_BAD_CREDENTIALS");
        return identity(account);
    }

    static Auth identity(JsonObject account) {
        var user=new User(str(account,"userId"),str(account,"username"),account.get("admin").getAsBoolean());
        return new Auth(user,obj("userId",user.id(),"username",user.name(),"admin",user.admin(),"balance",num(account,"balance")));
    }

    static JsonObject account(JsonObject state,User user) {
        var row=child(child(state,"users"),user.name());
        if(row==null||!user.id().equals(str(row,"userId"))) throw error(401,"E_NOT_AUTHENTICATED");
        return row;
    }

    private static JsonObject create(String name,String email,String password,boolean admin) {
        var salt=token(16);
        return obj("userId","u-"+token(8),"username",name,"email",email,"salt",salt,
            "hash",HexFormat.of().formatHex(derive(password,salt)),"admin",admin,"balance",admin?0:100_000_000);
    }

    private static byte[] derive(String password,String salt) {
        var spec=new PBEKeySpec(password.toCharArray(),salt.getBytes(StandardCharsets.UTF_8),600_000,256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        catch(GeneralSecurityException error) { throw new IllegalStateException("Password provider unavailable",error); }
        finally { spec.clearPassword(); }
    }
}
