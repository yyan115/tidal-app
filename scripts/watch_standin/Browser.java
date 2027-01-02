package io.github.yyan115.opentune.standin;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/**
 * Stands in for the browser. It takes the page for the sign-in and goes straight on to the address that the page names for the answer, as the browser does
 * when the listener has signed in there. Android hands that address to the app.
 */
public class Browser extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Uri page = getIntent().getData();
        if (page != null && "login.tidal.com".equals(page.getHost())) {
            Uri answer = Uri.parse(page.getQueryParameter("redirect_uri")).buildUpon().appendQueryParameter("code", "made-up")
                .appendQueryParameter("state", page.getQueryParameter("state")).build();
            startActivity(new Intent(Intent.ACTION_VIEW, answer).addCategory(Intent.CATEGORY_BROWSABLE));
        }
        finish();
    }
}
