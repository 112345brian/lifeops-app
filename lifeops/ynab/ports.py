"""What the YNAB use cases need from the outside world. The inner ring owns this
interface; `adapter.py` implements it against the REST API, tests implement it in memory."""
from typing import Protocol

from .domain import (Account, Category, CreateResult, MonthCategory, NewTxn, Txn, TxnUpdate,
                     UpdateResult)


class BudgetGateway(Protocol):
    def categories(self) -> list[Category]: ...
    def accounts(self) -> list[Account]: ...
    def unapproved(self) -> list[Txn]: ...
    def history(self, since_date: str) -> list[Txn]:
        """Every (approved or not) transaction on or after `since_date` (YYYY-MM-DD)."""
    def update(self, updates: list[TxnUpdate]) -> UpdateResult:
        """Apply the updates (the adapter chunks them); report sent vs. changed."""
    def create(self, txns: list[NewTxn]) -> CreateResult: ...
    def month_categories(self) -> list[MonthCategory]: ...
    def assign_budget(self, category_id: str, milliunits: int) -> None:
        """Set this month's budgeted amount for one category (milliunits)."""
