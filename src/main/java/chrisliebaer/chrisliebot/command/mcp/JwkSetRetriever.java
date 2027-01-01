package chrisliebaer.chrisliebot.command.mcp;

import com.google.gson.JsonParser;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jose.util.Resource;

import java.io.IOException;
import java.net.URL;

class JwkSetRetriever extends DefaultResourceRetriever {
	
	private static final int TIMEOUT_MILLIS = 5000;
	
	JwkSetRetriever() {
		super(TIMEOUT_MILLIS, TIMEOUT_MILLIS, JWKSourceBuilder.DEFAULT_HTTP_SIZE_LIMIT);
	}
	
	@Override
	public Resource retrieveResource(URL url) throws IOException {
		var resource = super.retrieveResource(url);
		
		var keySet = JsonParser.parseString(resource.getContent()).getAsJsonObject();
		
		// authentik stupid, me stupid, removing
		for (var key : keySet.getAsJsonArray("keys"))
			key.getAsJsonObject().remove("x5c");
		
		return new Resource(keySet.toString(), resource.getContentType());
	}
}
