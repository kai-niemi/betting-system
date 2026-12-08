CREATE DATABASE IF NOT EXISTS customer;
CREATE DATABASE IF NOT EXISTS wallet;
CREATE DATABASE IF NOT EXISTS wagering;

SET CLUSTER SETTING kv.rangefeed.enabled = true;

-- Integration-test databases (it profile). Never used by the demo.
CREATE DATABASE IF NOT EXISTS customer_it;
CREATE DATABASE IF NOT EXISTS wallet_it;
CREATE DATABASE IF NOT EXISTS wagering_it;
