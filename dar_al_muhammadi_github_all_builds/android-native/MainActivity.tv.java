package sy.damascus.daralmuhammadi.tv;

import android.os.Bundle;
import android.view.WindowManager;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    private LocalLanServer lanServer;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        lanServer = new LocalLanServer(this, 8080);
        lanServer.start();
    }

    @Override
    public void onDestroy() {
        if (lanServer != null) lanServer.stop();
        super.onDestroy();
    }
}
