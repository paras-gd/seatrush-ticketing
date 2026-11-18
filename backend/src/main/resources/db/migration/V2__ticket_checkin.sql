-- set when the ticket is scanned at the door; a ticket can only be checked in once
alter table tickets add column used_at timestamptz;
