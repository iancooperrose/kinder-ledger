# Kinder Ledger Version Notes

## v1.0.0
* Initial release
* HTMx web interface
* Initial data model
* Initial functions
* Initial tests
* initial api


## v1.1.0
* Add CLI interface for all web options and roles
* Add email support to send a spending balance report on demand
* Add slack support to send a spending balance report on demand
* export ledger from admin, web interface
* import ledger from admin, web interface
  * option to add transactions on import
  * option to truncate and add transactions on import
* On the Dashboard, put the full name under the kid's name
* make TLS/HTTPS public 
* run on port 8050
* Admin can create single use passwords for users (michelle, aimee, matt, kristin, laurel, nora, micah) and kids (connor, kate, coop). user and kids must change their password at their next login.
* Kids are read-only users that can only view their information, they cannot see any other kid's information.
* Let michelle, matt, aimee, micah, nora, kristin, and laurel add expense lines to spending for the kids

## v1.2.0
* Add TUI

## v2.0.0
* Add WASM web interface
* Add investment tracking
* kubernetes support

## v2.1.0
* add iphone client app