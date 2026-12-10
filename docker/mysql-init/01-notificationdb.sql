CREATE DATABASE IF NOT EXISTS notificationdb;                 -- creates the second database
GRANT ALL PRIVILEGES ON notificationdb.* TO 'ledger'@'%';     -- lets the ledger user use it