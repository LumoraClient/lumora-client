package dev.lumora.core.account;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Answers like Microsoft, Xbox and Minecraft. */
final class FakeServices implements MicrosoftLogin.Http {
    final List<String> asked = java.util.Collections.synchronizedList(new ArrayList<>());
    final Map<String, Answer> answers = new ConcurrentHashMap<>();

    FakeServices(String name, String uuid) {
        String token = "h." + Base64.getUrlEncoder().withoutPadding().encodeToString("{\"xuid\":\"77\"}".getBytes()) + ".s";
        answers.put(MicrosoftLogin.MICROSOFT + "token", ok("{\"access_token\":\"ms\",\"refresh_token\":\"new-refresh\"}"));
        answers.put(MicrosoftLogin.XBOX, ok("{\"Token\":\"xbl\",\"DisplayClaims\":{\"xui\":[{\"uhs\":\"hash\"}]}}"));
        answers.put(MicrosoftLogin.XSTS, ok("{\"Token\":\"xsts\"}"));
        answers.put(MicrosoftLogin.MINECRAFT + "authentication/login_with_xbox", ok("{\"access_token\":\"" + token + "\",\"expires_in\":86400}"));
        answers.put(MicrosoftLogin.MINECRAFT + "entitlements/mcstore", ok("{\"items\":[{\"name\":\"game_minecraft\"}]}"));
        answers.put(MicrosoftLogin.MINECRAFT + "minecraft/profile", ok("{\"id\":\"" + uuid + "\",\"name\":\"" + name + "\"}"));
    }

    static Answer ok(String body) {
        return new Answer(200, body);
    }

    @Override
    public Answer send(String url, Map<String, String> headers, String body) {
        asked.add(url + " " + body);
        return answers.getOrDefault(url, new Answer(500, ""));
    }
}
